import net from 'node:net';

function makeError(code, message) {
  const e = new Error(message);
  e.code = code;
  return e;
}

function encodePacket(id, type, body) {
  const payload = Buffer.from(body ?? '', 'utf8');
  const size = 4 + 4 + payload.length + 2;
  const buf = Buffer.alloc(4 + size);
  buf.writeInt32LE(size, 0);
  buf.writeInt32LE(id, 4);
  buf.writeInt32LE(type, 8);
  payload.copy(buf, 12);
  // null 終端 2 つは Buffer.alloc の 0 で満たされる。
  return buf;
}

export function createRconClient({ host = '127.0.0.1', port, password = '', timeoutMs = 2000 } = {}) {
  const effectiveTimeout = Number.isFinite(timeoutMs) && timeoutMs > 0 ? timeoutMs : 2000;
  const authPassword = typeof password === 'string' ? password : String(password ?? '');

  let socket = null;
  let buffer = Buffer.alloc(0);
  let packetQueue = [];
  let waiters = [];
  let nextId = 2;
  let connected = false;
  // 直列化キュー: connect / command を順序どおり実行する。
  let chain = Promise.resolve();

  function serialize(fn) {
    const run = chain.then(fn, fn);
    chain = run.catch(() => {});
    return run;
  }

  function removeWaiter(waiter) {
    waiters = waiters.filter((w) => w !== waiter);
    if (waiter.timer) {
      clearTimeout(waiter.timer);
      waiter.timer = null;
    }
  }

  function dispatchWaiters() {
    if (waiters.length === 0) {
      return;
    }
    const remaining = [];
    for (const waiter of waiters) {
      const idx = packetQueue.findIndex((pkt) => waiter.ids.includes(pkt.id));
      if (idx === -1) {
        remaining.push(waiter);
        continue;
      }
      const [pkt] = packetQueue.splice(idx, 1);
      if (waiter.timer) {
        clearTimeout(waiter.timer);
        waiter.timer = null;
      }
      waiter.resolve(pkt);
    }
    waiters = remaining;
  }

  function rejectAllWaiters(err) {
    const pending = waiters;
    waiters = [];
    for (const waiter of pending) {
      if (waiter.timer) {
        clearTimeout(waiter.timer);
        waiter.timer = null;
      }
      waiter.reject(err);
    }
  }

  function waitForPacket(ids, timeout) {
    const effective = Number.isFinite(timeout) && timeout > 0 ? timeout : effectiveTimeout;
    return new Promise((resolve, reject) => {
      const waiter = { ids, resolve, reject, timer: null };
      waiter.timer = setTimeout(() => {
        removeWaiter(waiter);
        reject(makeError('RCON_TIMEOUT', 'RCON operation timed out'));
      }, effective);
      if (typeof waiter.timer.unref === 'function') {
        // タイマ単体ではプロセスを生かさない (ソケットが保持する)。
        // ただし未接続時のハングを避けるため unref しない。
      }
      waiters.push(waiter);
      dispatchWaiters();
    });
  }

  function handleData(chunk) {
    buffer = buffer.length === 0 ? chunk : Buffer.concat([buffer, chunk]);
    for (;;) {
      if (buffer.length < 4) {
        break;
      }
      const size = buffer.readInt32LE(0);
      if (size < 10 || size > 1000000) {
        const err = makeError('RCON_ERROR', 'RCON protocol error');
        if (socket) {
          socket.destroy();
        }
        rejectAllWaiters(err);
        return;
      }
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
      packetQueue.push({ id, type, body });
    }
    dispatchWaiters();
  }

  function attachSocket(sock) {
    sock.on('data', handleData);
    sock.on('error', () => {
      rejectAllWaiters(makeError('RCON_ERROR', 'RCON connection error'));
    });
    sock.on('close', () => {
      connected = false;
      if (socket === sock) {
        socket = null;
      }
      rejectAllWaiters(makeError('RCON_ERROR', 'RCON connection closed'));
    });
  }

  async function writePacket(buf) {
    if (!socket || socket.destroyed) {
      throw makeError('RCON_ERROR', 'RCON is not connected');
    }
    await new Promise((resolve, reject) => {
      const onError = () => {
        reject(makeError('RCON_ERROR', 'RCON connection error'));
      };
      socket.once('error', onError);
      socket.write(buf, (err) => {
        socket.removeListener('error', onError);
        if (err) {
          reject(makeError('RCON_ERROR', 'RCON connection error'));
        } else {
          resolve();
        }
      });
    });
  }

  async function connectInternal() {
    if (connected && socket && !socket.destroyed) {
      return;
    }
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      throw makeError('RCON_ERROR', 'RCON port is invalid');
    }
    buffer = Buffer.alloc(0);
    packetQueue = [];
    rejectAllWaiters(makeError('RCON_ERROR', 'RCON connection reset'));

    const sock = net.createConnection({ host, port });
    socket = sock;
    attachSocket(sock);

    try {
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          cleanup();
          reject(makeError('RCON_TIMEOUT', 'RCON operation timed out'));
        }, effectiveTimeout);
        function cleanup() {
          clearTimeout(timer);
          sock.removeListener('connect', onConnect);
          sock.removeListener('error', onError);
        }
        function onConnect() {
          cleanup();
          resolve();
        }
        function onError() {
          cleanup();
          reject(makeError('RCON_ERROR', 'RCON connection failed'));
        }
        sock.once('connect', onConnect);
        sock.once('error', onError);
      });
    } catch (err) {
      try {
        sock.destroy();
      } catch {
        // ignore
      }
      if (socket === sock) {
        socket = null;
      }
      throw err;
    }

    connected = true;

    const authId = 1;
    try {
      await writePacket(encodePacket(authId, 3, authPassword));
      const authResp = await waitForPacket([authId, -1], effectiveTimeout);
      if (authResp.id === -1) {
        try {
          sock.destroy();
        } catch {
          // ignore
        }
        connected = false;
        if (socket === sock) {
          socket = null;
        }
        throw makeError('RCON_AUTH_FAILED', 'RCON authentication failed');
      }
    } catch (err) {
      if (err && err.code === 'RCON_AUTH_FAILED') {
        throw err;
      }
      try {
        sock.destroy();
      } catch {
        // ignore
      }
      connected = false;
      if (socket === sock) {
        socket = null;
      }
      if (err && (err.code === 'RCON_TIMEOUT' || err.code === 'RCON_ERROR')) {
        throw err;
      }
      throw makeError('RCON_ERROR', 'RCON connection error');
    }
  }

  async function commandInternal(cmd) {
    if (!connected || !socket || socket.destroyed) {
      throw makeError('RCON_ERROR', 'RCON is not connected');
    }
    const commandText = typeof cmd === 'string' ? cmd : String(cmd ?? '');
    const id = nextId;
    nextId += 1;
    if (nextId > 2147483646) {
      nextId = 2;
    }
    await writePacket(encodePacket(id, 2, commandText));
    const first = await waitForPacket([id, -1], effectiveTimeout);
    if (first.id === -1) {
      throw makeError('RCON_ERROR', 'RCON command failed');
    }
    let result = first.body;

    // 複数パケット応答: 短い待ちで追加パケットを結合する。
    // 最初のパケット取得後に切断された場合も応答として返す (stop 等で接続が閉じるため)。
    const extraWaitMs = Math.min(100, Math.max(10, Math.floor(effectiveTimeout / 20)));
    for (;;) {
      let extra;
      try {
        extra = await waitForPacket([id], extraWaitMs);
      } catch {
        break;
      }
      result += extra.body;
    }
    return result;
  }

  function connect() {
    return serialize(connectInternal);
  }

  function command(cmd) {
    return serialize(() => commandInternal(cmd));
  }

  function close() {
    connected = false;
    const sock = socket;
    socket = null;
    buffer = Buffer.alloc(0);
    packetQueue = [];
    rejectAllWaiters(makeError('RCON_ERROR', 'RCON connection closed'));
    if (sock) {
      try {
        sock.destroy();
      } catch {
        // ignore
      }
    }
  }

  return { connect, command, close };
}
