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

  function allocId() {
    const id = nextId;
    nextId += 1;
    if (nextId > 2147483646) {
      nextId = 2;
    }
    return id;
  }

  async function commandInternal(cmd) {
    if (!connected || !socket || socket.destroyed) {
      throw makeError('RCON_ERROR', 'RCON is not connected');
    }
    const commandText = typeof cmd === 'string' ? cmd : String(cmd ?? '');
    const id = allocId();
    // 番兵ID方式: コマンドの後に別IDの空コマンドを送り、番兵応答が返るまで読む。
    // サーバーは同一接続上で順に処理するため、番兵応答到達時点で先行コマンドの
    // 全パケットを結合済みになる（同一IDでは応答境界が識別できない）。
    // 番兵に応答しないサーバー向けに、最後のパケットから無通信が続いた場合の
    // アイドル待ちでも終了する（timeoutMs の範囲内）。
    const sentinelId = allocId();
    await writePacket(encodePacket(id, 2, commandText));
    try {
      await writePacket(encodePacket(sentinelId, 2, ''));
    } catch {
      // stop 等で送信前に切断された場合は、後続の受信/切断で判定する。
    }

    const deadline = Date.now() + effectiveTimeout;
    const idleMs = Math.min(1000, Math.max(250, Math.floor(effectiveTimeout / 4)));
    let result = '';
    let gotFirst = false;
    for (;;) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) {
        if (gotFirst) break;
        throw makeError('RCON_TIMEOUT', 'RCON operation timed out');
      }
      const waitMs = gotFirst ? Math.min(remaining, idleMs) : remaining;
      let pkt;
      try {
        pkt = await waitForPacket([id, sentinelId, -1], waitMs);
      } catch (err) {
        if (!gotFirst) throw err;
        // 最初のパケット取得後のタイムアウト/切断は応答として返す (stop 等で接続が閉じるため)。
        if (err && (err.code === 'RCON_TIMEOUT' || err.code === 'RCON_ERROR')) break;
        throw err;
      }
      if (pkt.id === -1) {
        if (!gotFirst) throw makeError('RCON_ERROR', 'RCON command failed');
        break;
      }
      if (pkt.id === sentinelId) {
        break; // 番兵応答は結果に結合しない
      }
      result += pkt.body;
      gotFirst = true;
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
