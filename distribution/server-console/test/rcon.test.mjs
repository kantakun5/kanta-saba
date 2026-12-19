import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { createRconClient } from '../lib/rcon.mjs';

const CORRECT_PASSWORD = 'test-password-12345';
const WRONG_PASSWORD = 'wrong-password-value';

function encodePacket(id, type, body) {
  const payload = Buffer.from(body ?? '', 'utf8');
  const size = 4 + 4 + payload.length + 2;
  const buf = Buffer.alloc(4 + size);
  buf.writeInt32LE(size, 0);
  buf.writeInt32LE(id, 4);
  buf.writeInt32LE(type, 8);
  payload.copy(buf, 12);
  return buf;
}

function attachPacketReader(socket, onPacket) {
  let buffer = Buffer.alloc(0);
  socket.on('data', (chunk) => {
    buffer = buffer.length === 0 ? chunk : Buffer.concat([buffer, chunk]);
    for (;;) {
      if (buffer.length < 4) {
        break;
      }
      const size = buffer.readInt32LE(0);
      if (buffer.length < 4 + size) {
        break;
      }
      const id = buffer.readInt32LE(4);
      const type = buffer.readInt32LE(8);
      const payloadLen = size - 10;
      const body = payloadLen > 0
        ? buffer.subarray(12, 12 + payloadLen).toString('utf8')
        : '';
      buffer = buffer.subarray(4 + size);
      onPacket({ id, type, body });
    }
  });
}

// options: { expectedPassword, onCommand(id, body, socket), silent }
async function startMockRcon(t, options = {}) {
  const expectedPassword = options.expectedPassword ?? CORRECT_PASSWORD;
  const sockets = new Set();
  const server = net.createServer((socket) => {
    sockets.add(socket);
    socket.on('close', () => sockets.delete(socket));
    socket.on('error', () => {});
    if (!options.silent) {
      attachPacketReader(socket, (pkt) => {
        if (pkt.type === 3) {
          if (pkt.body === expectedPassword) {
            socket.write(encodePacket(pkt.id, 0, ''));
          } else {
            socket.write(encodePacket(-1, 0, ''));
          }
          return;
        }
        if (pkt.type === 2 && typeof options.onCommand === 'function') {
          options.onCommand(pkt.id, pkt.body, socket);
        }
      });
    }
  });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  const port = server.address().port;
  t.after(async () => {
    for (const s of sockets) {
      try {
        s.destroy();
      } catch {
        // ignore
      }
    }
    await new Promise((resolve) => server.close(resolve));
  });
  return { server, port };
}

test('auth 成功後に command 応答を受け取れる', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, body, socket) {
      if (body === 'list') {
        socket.write(encodePacket(id, 0, 'There are 1 of a max of 20 players online: Steve'));
      } else {
        socket.write(encodePacket(id, 0, `echo:${body}`));
      }
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 2000,
  });
  try {
    await client.connect();
    const list = await client.command('list');
    assert.equal(list, 'There are 1 of a max of 20 players online: Steve');
    const echo = await client.command('tps');
    assert.equal(echo, 'echo:tps');
  } finally {
    client.close();
  }
});

test('auth 失敗で RCON_AUTH_FAILED となりパスワードを含まない', async (t) => {
  const { port } = await startMockRcon(t, {});
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: WRONG_PASSWORD,
    timeoutMs: 2000,
  });
  try {
    await assert.rejects(client.connect(), (err) => {
      assert.equal(err.code, 'RCON_AUTH_FAILED');
      assert.ok(!String(err.message).includes(WRONG_PASSWORD));
      return true;
    });
  } finally {
    client.close();
  }
});

test('複数パケット応答を結合する', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, _body, socket) {
      socket.write(encodePacket(id, 0, 'first-part-'));
      socket.write(encodePacket(id, 0, 'second-part'));
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 2000,
  });
  try {
    await client.connect();
    const out = await client.command('list');
    assert.equal(out, 'first-part-second-part');
  } finally {
    client.close();
  }
});

test('遅延して分割送信される複数パケット応答を全文結合し、残パケットが次コマンドに混入しない', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, body, socket) {
      if (body === 'big') {
        // 番兵ID方式: サーバー順序を模し、番兵 (空コマンド) 応答は全パート送信後に返す。
        socket.write(encodePacket(id, 0, 'AAA'));
        setTimeout(() => { try { socket.write(encodePacket(id, 0, 'BBB')); } catch { /* ignore */ } }, 180);
        setTimeout(() => { try { socket.write(encodePacket(id, 0, 'CCC')); } catch { /* ignore */ } }, 360);
      } else if (body === '') {
        setTimeout(() => { try { socket.write(encodePacket(id, 0, '')); } catch { /* ignore */ } }, 450);
      } else if (body === 'list') {
        socket.write(encodePacket(id, 0, 'players-response'));
      } else {
        socket.write(encodePacket(id, 0, `echo:${body}`));
      }
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 3000,
  });
  try {
    await client.connect();
    const out = await client.command('big');
    assert.equal(out, 'AAABBBCCC');
    const next = await client.command('list');
    assert.equal(next, 'players-response');
  } finally {
    client.close();
  }
});

test('番兵に応答しないサーバーでもアイドル待ちで応答本文を返す', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, body, socket) {
      if (body === 'list') {
        socket.write(encodePacket(id, 0, 'part1-'));
        setTimeout(() => { try { socket.write(encodePacket(id, 0, 'part2')); } catch { /* ignore */ } }, 150);
      }
      // 空コマンド (番兵) には応答しない。
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 2000,
  });
  try {
    await client.connect();
    const out = await client.command('list');
    assert.equal(out, 'part1-part2');
  } finally {
    client.close();
  }
});

test('パケットが TCP チャンクに分割されても読み取れる', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, body, socket) {
      // 番兵 (空コマンド) には応答しない。実サーバーの順序処理を模すため、
      // 分割書き込みと交錯させず、完了はアイドル待ち経路で検証する。
      if (body === '') return;
      const packet = encodePacket(id, 0, 'split-payload-response');
      const half = Math.floor(packet.length / 2);
      socket.write(packet.subarray(0, half));
      setTimeout(() => {
        try {
          socket.write(packet.subarray(half));
        } catch {
          // ignore
        }
      }, 10);
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 2000,
  });
  try {
    await client.connect();
    const out = await client.command('version');
    assert.equal(out, 'split-payload-response');
  } finally {
    client.close();
  }
});

test('応答がなければ RCON_TIMEOUT となりパスワードを含まない', async (t) => {
  const { port } = await startMockRcon(t, { silent: true });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 200,
  });
  try {
    await assert.rejects(client.connect(), (err) => {
      assert.equal(err.code, 'RCON_TIMEOUT');
      assert.ok(!String(err.message).includes(CORRECT_PASSWORD));
      return true;
    });
  } finally {
    client.close();
  }
});

test('command への応答がなければ RCON_TIMEOUT になる', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand() {
      // 応答しない。
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 250,
  });
  try {
    await client.connect();
    await assert.rejects(client.command('list'), (err) => {
      assert.equal(err.code, 'RCON_TIMEOUT');
      return true;
    });
  } finally {
    client.close();
  }
});

test('接続先がなければ RCON_ERROR になる', async (t) => {
  // リッスンしていないポートを得るため一度 listen して閉じる。
  const server = net.createServer();
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  await new Promise((resolve) => server.close(resolve));

  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 1000,
  });
  try {
    await assert.rejects(client.connect(), (err) => {
      assert.equal(err.code, 'RCON_ERROR');
      assert.ok(!String(err.message).includes(CORRECT_PASSWORD));
      return true;
    });
  } finally {
    client.close();
  }
});

test('応答後にサーバーが切断しても応答本文を返す', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, _body, socket) {
      socket.write(encodePacket(id, 0, 'Stopping the server'));
      socket.end();
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 2000,
  });
  try {
    await client.connect();
    const out = await client.command('stop');
    assert.equal(out, 'Stopping the server');
  } finally {
    client.close();
  }
});

test('close 後に command を送ると RCON_ERROR になる', async (t) => {
  const { port } = await startMockRcon(t, {
    onCommand(id, _body, socket) {
      socket.write(encodePacket(id, 0, 'ok'));
    },
  });
  const client = createRconClient({
    host: '127.0.0.1',
    port,
    password: CORRECT_PASSWORD,
    timeoutMs: 2000,
  });
  await client.connect();
  assert.equal(await client.command('list'), 'ok');
  client.close();
  await assert.rejects(client.command('list'), (err) => {
    assert.equal(err.code, 'RCON_ERROR');
    return true;
  });
});
