import net from "node:net";

function encode(id, type, body) {
  const payload = Buffer.from(body, "utf8");
  const size = 4 + 4 + payload.length + 2;
  const buf = Buffer.alloc(4 + size);
  buf.writeInt32LE(size, 0);
  buf.writeInt32LE(id, 4);
  buf.writeInt32LE(type, 8);
  payload.copy(buf, 12);
  buf.writeUInt8(0, 12 + payload.length);
  buf.writeUInt8(0, 13 + payload.length);
  return buf;
}

function decodeAvailable(buffer) {
  const packets = [];
  let offset = 0;
  while (buffer.length - offset >= 4) {
    const size = buffer.readInt32LE(offset);
    if (size < 10 || size > 4_000_000) {
      throw new Error(`bad rcon packet size ${size}`);
    }
    if (buffer.length - offset < 4 + size) break;
    const slice = buffer.subarray(offset + 4, offset + 4 + size);
    offset += 4 + size;
    const id = slice.readInt32LE(0);
    const type = slice.readInt32LE(4);
    const bodyLen = Math.max(0, slice.length - 8 - 2);
    const body = slice.subarray(8, 8 + bodyLen).toString("utf8");
    packets.push({ id, type, body });
  }
  return { packets, rest: buffer.subarray(offset) };
}

export function createRcon({ host, port, password, timeoutMs = 8000 }) {
  let socket = null;
  let buffer = Buffer.alloc(0);
  let nextId = 10;
  let chain = Promise.resolve();

  function send(id, type, body) {
    socket.write(encode(id, type, body));
  }

  function arm(predicate, ms) {
    return new Promise((resolve, reject) => {
      const found = [];
      let done = false;
      let quiet = null;
      const timer = setTimeout(() => finish(new Error("rcon timeout")), ms);

      function finish(err) {
        if (done) return;
        done = true;
        clearTimeout(timer);
        if (quiet) clearTimeout(quiet);
        socket.off("data", onData);
        socket.off("error", onError);
        if (err) reject(err);
        else resolve(found);
      }

      function consider(packets) {
        for (const pkt of packets) {
          if (predicate(pkt)) found.push(pkt);
        }
        if (found.length && !quiet) {
          quiet = setTimeout(() => finish(null), 100);
        }
      }

      function onData(chunk) {
        buffer = Buffer.concat([buffer, chunk]);
        try {
          const decoded = decodeAvailable(buffer);
          buffer = Buffer.from(decoded.rest);
          consider(decoded.packets);
        } catch (err) {
          finish(err);
        }
      }

      function onError(err) {
        if (found.length) finish(null);
        else finish(err);
      }

      socket.on("data", onData);
      socket.on("error", onError);
      try {
        const decoded = decodeAvailable(buffer);
        buffer = Buffer.from(decoded.rest);
        consider(decoded.packets);
      } catch (err) {
        finish(err);
      }
    });
  }

  async function exchange(type, body, auth) {
    const id = nextId;
    nextId += 1;
    const pending = arm((pkt) => pkt.id === id || (auth && pkt.id === -1), timeoutMs);
    send(id, type, body);
    const packets = await pending;
    if (auth && packets.some((pkt) => pkt.id === -1)) {
      throw new Error("rcon auth failed");
    }
    return packets.map((pkt) => pkt.body).join("");
  }

  return {
    async connect() {
      socket = net.connect({ host, port });
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          reject(new Error("rcon connect timeout"));
        }, timeoutMs);
        socket.once("connect", () => {
          clearTimeout(timer);
          resolve();
        });
        socket.once("error", (err) => {
          clearTimeout(timer);
          reject(err);
        });
      });
      await exchange(3, password, true);
    },
    command(body) {
      const run = chain.then(() => exchange(2, body, false));
      chain = run.then(
        () => {},
        () => {}
      );
      return run;
    },
    close() {
      if (socket) {
        socket.destroy();
        socket = null;
      }
    },
  };
}
