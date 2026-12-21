import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import test from 'node:test';
import { classifyTemps, createSystemMetrics } from '../lib/system-metrics.mjs';

const T0 = 1700000000000;

function fakeChild() {
  const child = new EventEmitter();
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  child.killed = false;
  child.kill = () => {
    child.killed = true;
    queueMicrotask(() => child.emit('close', 1));
    return true;
  };
  return child;
}

function psJson(overrides = {}) {
  return JSON.stringify({
    memory: {
      CommittedBytes: 1000,
      CommitLimit: 2000,
      PercentCommittedBytesInUse: 50,
      AvailableMBytes: 8000,
      CacheBytes: 500,
      PagesPerSec: 10,
      PageReadsPerSec: 2,
      PageWritesPerSec: 1,
    },
    disk: { DiskReadBytesPerSec: 1000, DiskWriteBytesPerSec: 2000 },
    network: { BytesReceivedPerSec: 3000, BytesSentPerSec: 4000 },
    process: null,
    lhmSensors: [{ Name: 'CPU Package', SensorType: 'Temperature', Value: 65 }],
    ...overrides,
  });
}

function makeOs(cores = 2) {
  const osFake = {
    cpusData: Array.from({ length: cores }, () => ({
      model: 'Test CPU',
      times: { user: 0, nice: 0, sys: 0, idle: 0, irq: 0 },
    })),
    totalmemValue: 1000,
    freememValue: 250,
    uptimeValue: 12345,
    cpus() {
      return this.cpusData;
    },
    totalmem() {
      return this.totalmemValue;
    },
    freemem() {
      return this.freememValue;
    },
    uptime() {
      return this.uptimeValue;
    },
  };
  return osFake;
}

function makeMetrics({ payloads = [psJson()], fetchImpl, statfsImpl, osFake, extra = {} } = {}) {
  const nowRef = { t: T0 };
  const calls = [];
  const childs = [];
  const queue = [...payloads];
  const spawnImpl = (cmd, args, opts) => {
    calls.push({ cmd, args, opts });
    const child = fakeChild();
    childs.push(child);
    const item = queue.length > 1 ? queue.shift() : queue[0];
    queueMicrotask(() => {
      if (item === 'NEVER') {
        return;
      }
      if (item && typeof item === 'object' && item.manual) {
        return;
      }
      const text = item && typeof item === 'object' && 'raw' in item ? item.raw : String(item);
      const code = item && typeof item === 'object' && 'code' in item ? item.code : 0;
      child.stdout.emit('data', Buffer.from(text));
      child.emit('close', code);
    });
    return child;
  };
  const fsModule = {
    statfsSync:
      statfsImpl ??
      (() => {
        throw new Error('no statfs');
      }),
  };
  const metrics = createSystemMetrics({
    now: () => nowRef.t,
    spawnImpl,
    osModule: osFake ?? makeOs(2),
    fsModule,
    fetchImpl:
      fetchImpl ??
      (async () => {
        const err = new Error('fetch failed');
        err.cause = { code: 'ECONNREFUSED' };
        throw err;
      }),
    ...extra,
  });
  return { metrics, calls, childs, nowRef, spawnImpl };
}

function lhmPayload(sensors) {
  return psJson({ lhmSensors: sensors });
}

test('CPU 差分（初回 0・2回目実値）・メモリ使用率', async () => {
  const osFake = makeOs(2);
  const { metrics } = makeMetrics({ osFake });
  const first = await metrics.refresh();
  assert.equal(first.cpu.model, 'Test CPU');
  assert.equal(first.cpu.cores, 2);
  assert.equal(first.cpu.usagePercent, 0);
  assert.deepEqual(first.cpu.perCore, [0, 0]);
  assert.equal(first.memory.totalBytes, 1000);
  assert.equal(first.memory.usedBytes, 750);
  assert.equal(first.memory.freeBytes, 250);
  assert.equal(first.memory.usedPercent, 75);

  osFake.cpusData = [
    { model: 'Test CPU', times: { user: 100, nice: 0, sys: 0, idle: 100, irq: 0 } },
    { model: 'Test CPU', times: { user: 0, nice: 0, sys: 0, idle: 100, irq: 0 } },
  ];
  const second = await metrics.refresh();
  assert.deepEqual(second.cpu.perCore, [50, 0]);
  assert.equal(second.cpu.usagePercent, 33.3);
});

test('CPU 使用率クランプと空 cpus の安全動作', async () => {
  const osFake = makeOs(1);
  osFake.cpusData = [
    { model: 'X', times: { user: 0, nice: 0, sys: 0, idle: 100, irq: 0 } },
  ];
  const { metrics } = makeMetrics({ osFake });
  await metrics.refresh();
  osFake.cpusData = [
    { model: 'X', times: { user: 300, nice: 0, sys: 0, idle: 0, irq: 0 } },
  ];
  const clamped = await metrics.refresh();
  assert.equal(clamped.cpu.usagePercent, 100);
  assert.deepEqual(clamped.cpu.perCore, [100]);

  const emptyOs = makeOs(0);
  emptyOs.cpusData = [];
  const { metrics: emptyMetrics } = makeMetrics({ osFake: emptyOs });
  const snap = await emptyMetrics.refresh();
  assert.equal(snap.cpu.cores, 0);
  assert.equal(snap.cpu.model, null);
  assert.equal(snap.cpu.usagePercent, 0);
  assert.deepEqual(snap.cpu.perCore, []);
});

test('メモリ NaN/Infinity は null になり落ちない', async () => {
  const osFake = makeOs(1);
  osFake.totalmemValue = Number.NaN;
  osFake.freememValue = Number.POSITIVE_INFINITY;
  const { metrics } = makeMetrics({
    osFake,
    payloads: [
      psJson({
        memory: {
          CommittedBytes: 100,
          CommitLimit: 10,
          PercentCommittedBytesInUse: 150,
          AvailableMBytes: 1,
          CacheBytes: 2,
          PagesPerSec: -5,
          PageReadsPerSec: 3,
          PageWritesPerSec: 4,
        },
      }),
    ],
  });
  const snap = await metrics.refresh();
  assert.equal(snap.memory.totalBytes, null);
  assert.equal(snap.memory.freeBytes, null);
  assert.equal(snap.memory.usedPercent, null);
  assert.equal(snap.memory.percentCommitted, 100);
  assert.equal(snap.memory.pagesPerSec, 0);
});

test('statfs 成功でドライブ空きを計算し失敗では null', async () => {
  let statfsArg = null;
  const { metrics } = makeMetrics({
    extra: { targetRoot: 'C:\\fugu\\slot-2' },
    statfsImpl: (p) => {
      statfsArg = p;
      return { bsize: 512, blocks: 1000, bavail: 250 };
    },
  });
  const snap = await metrics.refresh();
  assert.equal(statfsArg, 'C:\\');
  assert.equal(snap.disk.serverRootTotalBytes, 512000);
  assert.equal(snap.disk.serverRootFreeBytes, 128000);
  assert.equal(snap.disk.serverRootUsedPercent, 75);

  const failing = makeMetrics({
    extra: { targetRoot: 'C:\\fugu\\slot-2' },
    statfsImpl: () => {
      throw new Error('boom');
    },
  });
  const failSnap = await failing.metrics.refresh();
  assert.equal(failSnap.disk.serverRootFreeBytes, null);
  assert.equal(failSnap.disk.serverRootTotalBytes, null);
  assert.equal(failSnap.disk.serverRootUsedPercent, null);
  assert.equal(failSnap.disk.readBytesPerSec, 1000);

  let called = 0;
  const noRoot = makeMetrics({
    statfsImpl: () => {
      called += 1;
      return { bsize: 1, blocks: 1, bavail: 0 };
    },
  });
  const noRootSnap = await noRoot.metrics.refresh();
  assert.equal(called, 0);
  assert.equal(noRootSnap.disk.serverRootTotalBytes, null);
});

test('PowerShell 正常パース（メモリ/ディスク/ネットワーク/温度）', async () => {
  const { metrics } = makeMetrics();
  const snap = await metrics.refresh();
  assert.equal(snap.stale, false);
  assert.equal(snap.errorCode, null);
  assert.equal(snap.sampledAt, new Date(T0).toISOString());
  assert.equal(snap.memory.committedBytes, 1000);
  assert.equal(snap.memory.commitLimitBytes, 2000);
  assert.equal(snap.disk.readBytesPerSec, 1000);
  assert.equal(snap.network.rxBytesPerSec, 3000);
  assert.equal(snap.process, null);
  assert.deepEqual(snap.temps, {
    available: true,
    source: 'librehardwaremonitor-wmi',
    cpuC: 65,
    cpuPackageC: 65,
    gpuC: null,
    motherboardC: null,
    errorCode: null,
  });
});

test('PowerShell 部分欠損でも stale にならず項目は null', async () => {
  const { metrics } = makeMetrics({
    payloads: [JSON.stringify({ memory: null, disk: null, network: null, process: null, lhmSensors: [] })],
  });
  const snap = await metrics.refresh();
  assert.equal(snap.stale, false);
  assert.equal(snap.memory.committedBytes, null);
  assert.equal(snap.disk.readBytesPerSec, null);
  assert.equal(snap.network.rxBytesPerSec, null);
});

test('PowerShell 非 JSON / 非ゼロ終了時は前回値を stale 保持する', async () => {
  const { metrics } = makeMetrics({
    payloads: [psJson(), 'this is not json', { raw: psJson(), code: 3 }],
  });
  const first = await metrics.refresh();
  assert.equal(first.stale, false);
  const second = await metrics.refresh();
  assert.equal(second.stale, true);
  assert.equal(second.errorCode, 'COUNTERS_UNAVAILABLE');
  assert.equal(second.sampledAt, first.sampledAt);
  assert.equal(second.memory.committedBytes, 1000);
  const third = await metrics.refresh();
  assert.equal(third.stale, true);
  assert.equal(third.errorCode, 'COUNTERS_UNAVAILABLE');
});

test('PowerShell 失敗で前回スナップショットが無い場合は counter 系 null', async () => {
  const { metrics } = makeMetrics({ payloads: ['nope'] });
  const snap = await metrics.refresh();
  assert.equal(snap.stale, true);
  assert.equal(snap.errorCode, 'COUNTERS_UNAVAILABLE');
  assert.equal(snap.memory.committedBytes, null);
  assert.equal(snap.disk.readBytesPerSec, null);
  assert.equal(snap.network.rxBytesPerSec, null);
  assert.equal(snap.process, null);
});

test('PowerShell タイムアウトで kill され stale になる', async () => {
  const { metrics, childs } = makeMetrics({
    payloads: ['NEVER'],
    extra: { powershellTimeoutMs: 30 },
  });
  const snap = await metrics.refresh();
  assert.equal(childs[0].killed, true);
  assert.equal(snap.stale, true);
  assert.equal(snap.errorCode, 'COUNTERS_UNAVAILABLE');
});

test('タイムアウト clamp: 極端なPS指定でもinterval内に収まる', async () => {
  // interval=500ms、ps=3500ms指定 → min(4000, interval-100)=400msにクランプ。
  const psClamped = makeMetrics({
    payloads: ['NEVER'],
    extra: { intervalMs: 500, powershellTimeoutMs: 3500 },
  });
  const psStarted = Date.now();
  const psSnap = await psClamped.metrics.refresh();
  const psElapsed = Date.now() - psStarted;
  assert.equal(psClamped.childs[0].killed, true);
  assert.equal(psSnap.stale, true);
  assert.ok(psElapsed < 2000, `psElapsed=${psElapsed}ms`);

  // 下限100ms: ps=1ms指定でも即時にはならず、100ms程度でkillされる。
  const psMin = makeMetrics({
    payloads: ['NEVER'],
    extra: { powershellTimeoutMs: 1 },
  });
  const minStarted = Date.now();
  await psMin.metrics.refresh();
  const minElapsed = Date.now() - minStarted;
  assert.equal(psMin.childs[0].killed, true);
  assert.ok(minElapsed >= 90, `minElapsed=${minElapsed}ms`);
  assert.ok(minElapsed < 2000, `minElapsed=${minElapsed}ms`);
});

test('タイムアウト clamp: 極端なHTTP指定でも1000ms程度に収まる', async () => {
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: (url, opts) =>
      new Promise((resolve, reject) => {
        opts.signal.addEventListener('abort', () => {
          const err = new Error('aborted');
          err.name = 'AbortError';
          reject(err);
        });
      }),
    extra: { lhmHttpTimeoutMs: 999999 },
  });
  const started = Date.now();
  const snap = await metrics.refresh();
  const elapsed = Date.now() - started;
  assert.equal(snap.temps.available, false);
  assert.equal(snap.temps.errorCode, 'LHM_NOT_RUNNING');
  assert.ok(elapsed >= 900, `elapsed=${elapsed}ms`);
  assert.ok(elapsed < 3000, `elapsed=${elapsed}ms`);
});

test('PowerShell: closeが来なくてもexit猶予（300ms）で解決しstdoutを取りこぼさない', async () => {
  const nowRef = { t: T0 };
  let childRef = null;
  const spawnImpl = () => {
    childRef = fakeChild();
    queueMicrotask(() => {
      childRef.stdout.emit('data', Buffer.from(psJson()));
      childRef.emit('exit', 0);
    });
    return childRef;
  };
  const metrics = createSystemMetrics({
    now: () => nowRef.t,
    spawnImpl,
    osModule: makeOs(2),
    fsModule: {
      statfsSync: () => {
        throw new Error('no statfs');
      },
    },
    fetchImpl: async () => {
      throw new Error('unused');
    },
  });
  const started = Date.now();
  const snap = await metrics.refresh();
  const elapsed = Date.now() - started;
  assert.equal(snap.stale, false);
  assert.equal(snap.memory.committedBytes, 1000);
  assert.ok(elapsed >= 250, `elapsed=${elapsed}ms`);
  assert.ok(elapsed < 2000, `elapsed=${elapsed}ms`);
});

test('初回 disk/network の 0 値を捨て、2回目は 0 を採用する', async () => {
  const zero = psJson({
    disk: { DiskReadBytesPerSec: 0, DiskWriteBytesPerSec: 0 },
    network: { BytesReceivedPerSec: 0, BytesSentPerSec: 0 },
  });
  const { metrics } = makeMetrics({ payloads: [zero, zero] });
  const first = await metrics.refresh();
  assert.equal(first.disk.readBytesPerSec, null);
  assert.equal(first.disk.writeBytesPerSec, null);
  assert.equal(first.network.rxBytesPerSec, null);
  const second = await metrics.refresh();
  assert.equal(second.disk.readBytesPerSec, 0);
  assert.equal(second.network.rxBytesPerSec, 0);
});

test('子環境は許可リスト＋FUGU_METRICS_PID のみ、スクリプトに PID を埋め込まない', async () => {
  const { metrics, calls } = makeMetrics({
    extra: {
      env: {
        SystemRoot: 'C:\\Windows',
        windir: 'C:\\Windows',
        PATH: 'C:\\Windows\\System32',
        TEMP: 'C:\\Temp',
        TMP: 'C:\\Temp',
        SECRET_TOKEN: 'do-not-pass',
        FOO: 'bar',
      },
    },
  });
  metrics.setServerPid(12345);
  await metrics.refresh();
  assert.equal(calls.length, 1);
  assert.equal(calls[0].cmd, 'powershell.exe');
  assert.deepEqual(calls[0].args.slice(0, 4), [
    '-NoProfile',
    '-NonInteractive',
    '-ExecutionPolicy',
    'Bypass',
  ]);
  assert.equal(calls[0].args[4], '-Command');
  const script = calls[0].args[5];
  assert.ok(script.includes('$env:FUGU_METRICS_PID'));
  assert.ok(!script.includes('12345'));
  assert.ok(!script.includes('Get-Counter'));
  assert.equal(calls[0].opts.shell, false);
  assert.equal(calls[0].opts.windowsHide, true);
  assert.deepEqual(Object.keys(calls[0].opts.env).sort(), [
    'FUGU_METRICS_PID',
    'PATH',
    'SystemRoot',
    'TEMP',
    'TMP',
    'windir',
  ]);
  assert.equal(calls[0].opts.env.FUGU_METRICS_PID, '12345');
  assert.equal(calls[0].opts.env.SECRET_TOKEN, undefined);

  metrics.setServerPid(null);
  await metrics.refresh();
  assert.equal(calls[1].opts.env.FUGU_METRICS_PID, '');

  metrics.setServerPid(1.5);
  await metrics.refresh();
  assert.equal(calls[2].opts.env.FUGU_METRICS_PID, '');
});

test('プロセス CPU 差分と PID 変更時の基準リセット', async () => {
  const proc = (pid, cpu) =>
    psJson({
      process: { Id: pid, WorkingSet64: 1000, PrivateMemorySize64: 2000, CPU: cpu },
    });
  const { metrics, nowRef } = makeMetrics({ payloads: [proc(111, 10), proc(111, 15), proc(222, 100)] });
  metrics.setServerPid(111);
  const first = await metrics.refresh();
  assert.deepEqual(first.process, {
    pid: 111,
    workingSetBytes: 1000,
    privateBytes: 2000,
    cpuPercent: 0,
  });
  nowRef.t += 10000;
  const second = await metrics.refresh();
  assert.equal(second.process.cpuPercent, 25);
  metrics.setServerPid(222);
  nowRef.t += 10000;
  const third = await metrics.refresh();
  assert.equal(third.process.pid, 222);
  assert.equal(third.process.cpuPercent, 0);
});

test('LHM WMI 分類（Intel の Package/GPU/Motherboard、HotSpot 除外）', async () => {
  let fetchCalled = 0;
  const { metrics } = makeMetrics({
    payloads: [
      lhmPayload([
        { Name: 'CPU Package', SensorType: 'Temperature', Value: 65 },
        { Name: 'Core Max', SensorType: 'Temperature', Value: 70 },
        { Name: 'GPU Core', SensorType: 'Temperature', Value: 48 },
        { Name: 'GPU Hot Spot', SensorType: 'Temperature', Value: 90 },
        { Name: 'Motherboard', SensorType: 'Temperature', Value: 38 },
      ]),
    ],
    fetchImpl: async () => {
      fetchCalled += 1;
      throw new Error('should not be called');
    },
  });
  const snap = await metrics.refresh();
  assert.equal(fetchCalled, 0);
  assert.equal(snap.temps.cpuPackageC, 65);
  assert.equal(snap.temps.cpuC, 65);
  assert.equal(snap.temps.gpuC, 48);
  assert.equal(snap.temps.motherboardC, 38);
});

test('classifyTemps: AMD・GPU除外語・範囲外・非温度センサー', () => {
  assert.deepEqual(
    classifyTemps([
      { Name: 'Core (Tctl/Tdie)', SensorType: 'Temperature', Value: 62 },
      { Name: 'GPU Core', SensorType: 'Temperature', Value: 48 },
      { Name: 'System', SensorType: 'Temperature', Value: 40 },
    ]),
    { cpuC: 62, cpuPackageC: 62, gpuC: 48, motherboardC: 40 },
  );
  // 除外語のみの GPU センサーは採用せず、フォールバックで gpuC にも入れない。
  assert.equal(
    classifyTemps([{ Name: 'GPU Memory Junction', SensorType: 'Temperature', Value: 80 }]).gpuC,
    null,
  );
  assert.equal(
    classifyTemps([{ Name: 'GPU Hot Spot', SensorType: 'Temperature', Value: 90 }]).gpuC,
    null,
  );
  assert.equal(
    classifyTemps([{ Name: 'GPU Hotspot', SensorType: 'Temperature', Value: 90 }]).gpuC,
    null,
  );
  assert.equal(
    classifyTemps([{ Name: 'GPU Memory', SensorType: 'Temperature', Value: 70 }]).gpuC,
    null,
  );
  assert.deepEqual(
    classifyTemps([
      { Name: 'cpu package', SensorType: 'Temperature', Value: -41 },
      { Name: 'GPU Core', SensorType: 'Temperature', Value: 151 },
      { Name: 'Core Max', SensorType: 'Temperature', Value: Number.NaN },
      { Name: 'Motherboard', SensorType: 'Fan', Value: 40 },
    ]),
    { cpuC: null, cpuPackageC: null, gpuC: null, motherboardC: null },
  );
  assert.deepEqual(classifyTemps(null), {
    cpuC: null,
    cpuPackageC: null,
    gpuC: null,
    motherboardC: null,
  });
});

test('classifyTemps: 温度値は小数1桁に丸める', () => {
  assert.deepEqual(
    classifyTemps([
      { Name: 'CPU Package', SensorType: 'Temperature', Value: 62.26 },
      { Name: 'GPU Core', SensorType: 'Temperature', Value: 47.94 },
      { Name: 'Motherboard', SensorType: 'Temperature', Value: 38.04 },
    ]),
    { cpuC: 62.3, cpuPackageC: 62.3, gpuC: 47.9, motherboardC: 38 },
  );
});

test('classifyTemps: 実在ラベル（CPU/Core (Tctl/Tdie)/System、Socket・CCD・GPU VR SoC）', () => {
  const s = (Name, Value) => ({ Name, SensorType: 'Temperature', Value });
  // 順序に依存せず Package (Core (Tctl/Tdie)) が cpuC/cpuPackageC に入り、System がマザーボードになる。
  assert.deepEqual(
    classifyTemps([
      s('CCD1 (Tdie)', 46.5),
      s('CPU Socket', 43.5),
      s('GPU VR SoC', 42),
      s('DIMM #0', 36.3),
      s('VRM MOS', 73),
      s('System', 39),
      s('CPU', 57),
      s('Core (Tctl/Tdie)', 58.6),
    ]),
    { cpuC: 58.6, cpuPackageC: 58.6, gpuC: null, motherboardC: 39 },
  );
  // CPU Socket 単体は CPU 温度に採用しない。
  assert.deepEqual(classifyTemps([s('CPU Socket', 43.5)]), {
    cpuC: null,
    cpuPackageC: null,
    gpuC: null,
    motherboardC: null,
  });
  // CPU 完全一致は cpuC（Package が無いので cpuPackageC は null）。
  assert.deepEqual(classifyTemps([s('CPU', 57), s('System', 39)]), {
    cpuC: 57,
    cpuPackageC: null,
    gpuC: null,
    motherboardC: 39,
  });
  // CCD は CPU 本体が無い場合の補助（cpuC のみ。Package にはしない）。
  assert.deepEqual(classifyTemps([s('CCD1 (Tdie)', 46.5)]), {
    cpuC: 46.5,
    cpuPackageC: null,
    gpuC: null,
    motherboardC: null,
  });
  // Package / Tctl/Tdie 単体名も cpuPackageC（兼 cpuC）になる。
  assert.deepEqual(classifyTemps([s('Package', 60)]), {
    cpuC: 60,
    cpuPackageC: 60,
    gpuC: null,
    motherboardC: null,
  });
  assert.deepEqual(classifyTemps([s('Tctl/Tdie', 61)]), {
    cpuC: 61,
    cpuPackageC: 61,
    gpuC: null,
    motherboardC: null,
  });
  // HTTP 由来の実データは Text を優先（Name が残っていても Text を正式名として扱う）。
  assert.deepEqual(
    classifyTemps([
      { Text: 'Core (Tctl/Tdie)', Name: 'Wrong Name', SensorType: 'Temperature', Value: 57 },
    ]),
    { cpuC: 57, cpuPackageC: 57, gpuC: null, motherboardC: null },
  );
});

test('LHM HTTP フォールバック: RawValue 優先・redirect=error・signal 渡し', async () => {
  let seenUrl = null;
  let seenOpts = null;
  const tree = {
    Children: [
      { Type: 'Temperature', Name: 'CPU Core', RawValue: 61, Value: '999 °C' },
      { Type: 'Temperature', Name: 'GPU Core', RawValue: 47, Value: '47 °F' },
    ],
  };
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async (url, opts) => {
      seenUrl = url;
      seenOpts = opts;
      return {
        ok: true,
        status: 200,
        headers: { get: () => null },
        text: async () => JSON.stringify(tree),
      };
    },
  });
  const snap = await metrics.refresh();
  assert.equal(seenUrl, 'http://127.0.0.1:8085/data.json');
  assert.equal(seenOpts.redirect, 'error');
  assert.ok(seenOpts.signal instanceof AbortSignal);
  assert.equal(snap.temps.source, 'librehardwaremonitor-http');
  assert.equal(snap.temps.cpuC, 61);
  assert.equal(snap.temps.gpuC, 47);
  assert.equal(snap.temps.errorCode, null);
});

test('LHM HTTP: °C 表記のみ採用（°F・カンマ小数を拒否）', async () => {
  const tree = {
    Children: [
      { Type: 'Temperature', Name: 'CPU Package', Value: '55.5 °C' },
      { Type: 'Temperature', Name: 'GPU Core', Value: '55,5 °C' },
      { Type: 'Temperature', Name: 'Motherboard', Value: '100 °F' },
    ],
  };
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify(tree),
    }),
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.cpuPackageC, 55.5);
  assert.equal(snap.temps.cpuC, 55.5);
  assert.equal(snap.temps.gpuC, null);
  assert.equal(snap.temps.motherboardC, null);
  assert.equal(snap.temps.available, true);
});

test('LHM HTTP: 実機 data.json 形状（Text・RawValue "57.0 °C"・実在ラベル）', async () => {
  const tempNode = (id, Text, value) => ({
    id,
    Text,
    Type: 'Temperature',
    Value: `${value} °C`,
    RawValue: `${value} °C`,
    SensorId: `/sensor/${id}`,
    Children: [],
  });
  const tree = {
    id: 0,
    Text: 'Sensor',
    Type: 'Sensor',
    Children: [
      {
        id: 1,
        Text: 'DESKTOP',
        Type: 'Computer',
        Children: [
          {
            id: 2,
            Text: 'Temperatures',
            Type: 'Group',
            Children: [
              tempNode(3, 'CCD1 (Tdie)', '46.5'),
              tempNode(4, 'CPU Socket', '43.5'),
              tempNode(5, 'GPU VR SoC', '42.0'),
              tempNode(6, 'CPU', '57.0'),
              tempNode(7, 'Core (Tctl/Tdie)', '58.6'),
              tempNode(8, 'System', '39.0'),
              tempNode(9, 'VRM MOS', '73.0'),
              tempNode(10, 'DIMM #0', '36.3'),
            ],
          },
        ],
      },
    ],
  };
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify(tree),
    }),
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.source, 'librehardwaremonitor-http');
  assert.equal(snap.temps.available, true);
  assert.equal(snap.temps.cpuPackageC, 58.6);
  assert.equal(snap.temps.cpuC, 58.6);
  assert.equal(snap.temps.motherboardC, 39);
  assert.equal(snap.temps.gpuC, null);
  assert.equal(snap.temps.errorCode, null);
});

test('LHM HTTP: Text 優先・Name フォールバック・RawValue 形式バリエーション', async () => {
  const tree = {
    Children: [
      // Text を Name より優先し、符号・空白付き °C 文字列 RawValue を採用（Value の 1 °C は使わない）。
      { Type: 'Temperature', Text: 'Core (Tctl/Tdie)', Name: 'Wrong Name', RawValue: ' +62.5 °C ', Value: '1 °C' },
      // Text が非文字列なら Name へフォールバックし、数値文字列 RawValue を採用。
      { Type: 'Temperature', Text: 123, Name: 'GPU Core', RawValue: '47', Value: '47 °F' },
      // RawValue が無ければ Value の整数 °C 文字列へフォールバック。
      { Type: 'Temperature', Text: 'System', Value: '39 °C' },
    ],
  };
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify(tree),
    }),
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.cpuPackageC, 62.5);
  assert.equal(snap.temps.cpuC, 62.5);
  assert.equal(snap.temps.gpuC, 47);
  assert.equal(snap.temps.motherboardC, 39);
  assert.equal(snap.temps.errorCode, null);
});

test('LHM HTTP: RawValue の °F・カンマ小数・範囲外 °C は採用しない', async () => {
  const tree = {
    Children: [
      { Type: 'Temperature', Text: 'CPU Package', RawValue: '130 °F', Value: '130 °F' },
      { Type: 'Temperature', Text: 'GPU Core', RawValue: '55,5 °C', Value: '55,5 °C' },
      { Type: 'Temperature', Text: 'System', RawValue: '200 °C', Value: '200 °C' },
      { Type: 'Temperature', Text: 'CPU', RawValue: '-50 °C', Value: '-50 °C' },
    ],
  };
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify(tree),
    }),
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.available, false);
  assert.equal(snap.temps.cpuC, null);
  assert.equal(snap.temps.cpuPackageC, null);
  assert.equal(snap.temps.gpuC, null);
  assert.equal(snap.temps.motherboardC, null);
  assert.equal(snap.temps.errorCode, 'NO_SENSORS');
});

const httpInvalidCases = [
  [
    '非 JSON',
    async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => 'not json',
    }),
  ],
  [
    'Content-Length 1MB 超',
    async () => ({
      ok: true,
      status: 200,
      headers: { get: () => String(1024 * 1024 + 1) },
      text: async () => '{}',
    }),
  ],
  [
    '応答本文 1MB 超',
    async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => 'x'.repeat(1024 * 1024 + 1),
    }),
  ],
  [
    '深さ超過',
    async () => {
      let node = { Type: 'Temperature', Name: 'CPU Core', RawValue: 60 };
      for (let i = 0; i < 40; i += 1) {
        node = { Children: [node] };
      }
      return {
        ok: true,
        status: 200,
        headers: { get: () => null },
        text: async () => JSON.stringify(node),
      };
    },
  ],
  [
    'HTTP 500',
    async () => ({
      ok: false,
      status: 500,
      headers: { get: () => null },
      text: async () => '{}',
    }),
  ],
  [
    'redirect 応答 (302)',
    async () => ({
      ok: false,
      status: 302,
      headers: { get: () => null },
      text: async () => '{}',
    }),
  ],
  [
    '非オブジェクト根',
    async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => '[1,2,3]',
    }),
  ],
];

for (const [name, fetchImpl] of httpInvalidCases) {
  test(`LHM HTTP 不正応答は LHM_INVALID: ${name}`, async () => {
    const { metrics } = makeMetrics({
      payloads: [psJson({ lhmSensors: null })],
      fetchImpl,
    });
    const snap = await metrics.refresh();
    assert.equal(snap.temps.available, false);
    assert.equal(snap.temps.source, 'none');
    assert.equal(snap.temps.errorCode, 'LHM_INVALID');
  });
}

test('LHM 未起動は LHM_NOT_RUNNING、センサー0件は NO_SENSORS', async () => {
  const refused = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => {
      const err = new Error('fetch failed');
      err.cause = { code: 'ECONNREFUSED' };
      throw err;
    },
  });
  const refusedSnap = await refused.metrics.refresh();
  assert.equal(refusedSnap.temps.available, false);
  assert.equal(refusedSnap.temps.errorCode, 'LHM_NOT_RUNNING');

  const noSensors = makeMetrics({
    payloads: [psJson({ lhmSensors: [] })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify({ Children: [{ Type: 'Fan', Name: 'Fan 1' }] }),
    }),
  });
  const noSensorSnap = await noSensors.metrics.refresh();
  assert.equal(noSensorSnap.temps.available, false);
  assert.equal(noSensorSnap.temps.errorCode, 'NO_SENSORS');
});

test('WMI 空配列[]＋HTTP接続不可は NO_SENSORS（WMI未応答nullとは区別）', async () => {
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: [] })],
    fetchImpl: async () => {
      const err = new Error('fetch failed');
      err.cause = { code: 'ECONNREFUSED' };
      throw err;
    },
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.available, false);
  assert.equal(snap.temps.errorCode, 'NO_SENSORS');
});

test('LHM HTTP: 実undici形状のredirect拒否causeは LHM_INVALID', async () => {
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => {
      throw new TypeError('fetch failed', {
        cause: new Error('unexpected redirect status code'),
      });
    },
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.available, false);
  assert.equal(snap.temps.errorCode, 'LHM_INVALID');

  const codeVariant = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => {
      const cause = new Error('unexpected redirect status code');
      cause.code = 'UND_ERR_REDIRECT';
      throw new TypeError('fetch failed', { cause });
    },
  });
  const codeSnap = await codeVariant.metrics.refresh();
  assert.equal(codeSnap.temps.errorCode, 'LHM_INVALID');
});

test('LHM HTTP: 1MB超ストリームは途中で打ち切り LHM_INVALID（text()は使わない）', async () => {
  let cancelled = false;
  let textCalled = false;
  const stream = new ReadableStream({
    start(controller) {
      controller.enqueue(new Uint8Array(600 * 1024));
      controller.enqueue(new Uint8Array(600 * 1024));
      controller.enqueue(new Uint8Array(600 * 1024));
    },
    cancel() {
      cancelled = true;
    },
  });
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      body: stream,
      text: async () => {
        textCalled = true;
        return '{}';
      },
    }),
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.available, false);
  assert.equal(snap.temps.errorCode, 'LHM_INVALID');
  assert.equal(cancelled, true);
  assert.equal(textCalled, false);
});

test('LHM HTTP: 1MB未満ストリームは正常にJSONとして読む', async () => {
  const json = JSON.stringify({
    Children: [{ Type: 'Temperature', Name: 'GPU Core', RawValue: 47.94, Value: '47.9 °C' }],
  });
  const bytes = new TextEncoder().encode(json);
  const stream = new ReadableStream({
    start(controller) {
      controller.enqueue(bytes.slice(0, 10));
      controller.enqueue(bytes.slice(10));
      controller.close();
    },
  });
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      body: stream,
      text: async () => {
        throw new Error('text should not be called for stream responses');
      },
    }),
  });
  const snap = await metrics.refresh();
  assert.equal(snap.temps.source, 'librehardwaremonitor-http');
  assert.equal(snap.temps.gpuC, 47.9);
  assert.equal(snap.temps.errorCode, null);
});

test('PS失敗＋前回なし: HTTP接続不可はLHM_NOT_RUNNING、HTTP有効なら温度取得、不正はLHM_INVALID', async () => {
  let refusedCalls = 0;
  const refused = makeMetrics({
    payloads: ['nope'],
    fetchImpl: async () => {
      refusedCalls += 1;
      const err = new Error('fetch failed');
      err.cause = { code: 'ECONNREFUSED' };
      throw err;
    },
  });
  const refusedSnap = await refused.metrics.refresh();
  assert.equal(refusedSnap.stale, true);
  assert.equal(refusedSnap.errorCode, 'COUNTERS_UNAVAILABLE');
  assert.equal(refusedSnap.temps.available, false);
  assert.equal(refusedSnap.temps.errorCode, 'LHM_NOT_RUNNING');
  assert.equal(refusedCalls, 1);

  const tree = {
    Children: [
      { Type: 'Temperature', Name: 'CPU Package', RawValue: 55.54, Value: '55.5 °C' },
      { Type: 'Temperature', Name: 'GPU Core', RawValue: 47, Value: '47 °C' },
    ],
  };
  const valid = makeMetrics({
    payloads: ['nope'],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => JSON.stringify(tree),
    }),
  });
  const validSnap = await valid.metrics.refresh();
  assert.equal(validSnap.stale, true);
  assert.equal(validSnap.errorCode, 'COUNTERS_UNAVAILABLE');
  assert.equal(validSnap.temps.available, true);
  assert.equal(validSnap.temps.source, 'librehardwaremonitor-http');
  assert.equal(validSnap.temps.cpuPackageC, 55.5);
  assert.equal(validSnap.temps.gpuC, 47);

  const invalid = makeMetrics({
    payloads: ['nope'],
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      headers: { get: () => null },
      text: async () => 'not json',
    }),
  });
  const invalidSnap = await invalid.metrics.refresh();
  assert.equal(invalidSnap.temps.available, false);
  assert.equal(invalidSnap.temps.errorCode, 'LHM_INVALID');
});

test('PS失敗＋前回なしで残予算が無い場合はHTTPフォールバックをスキップ', async () => {
  const nowRef = { t: T0 };
  let fetchCalled = 0;
  const spawnImpl = () => {
    const child = fakeChild();
    queueMicrotask(() => {
      nowRef.t += 6000;
      child.stdout.emit('data', Buffer.from('nope'));
      child.emit('close', 0);
    });
    return child;
  };
  const metrics = createSystemMetrics({
    now: () => nowRef.t,
    spawnImpl,
    osModule: makeOs(2),
    fsModule: {
      statfsSync: () => {
        throw new Error('no statfs');
      },
    },
    fetchImpl: async () => {
      fetchCalled += 1;
      throw new Error('should not be called');
    },
    intervalMs: 5000,
  });
  const snap = await metrics.refresh();
  assert.equal(snap.stale, true);
  assert.equal(snap.temps.errorCode, 'LHM_NOT_RUNNING');
  assert.equal(fetchCalled, 0);
});

test('noteDemand: 未取得時は即時 refresh、TTL 内は送らない、TTL 超過で即時 refresh', async () => {
  const { metrics, calls, nowRef } = makeMetrics({ payloads: [psJson()] });
  metrics.noteDemand();
  assert.equal(calls.length, 1);
  await new Promise((r) => setImmediate(r));
  assert.ok(metrics.get() !== null);

  nowRef.t += 10000;
  metrics.noteDemand();
  assert.equal(calls.length, 1);

  nowRef.t += 21000;
  metrics.noteDemand();
  assert.equal(calls.length, 2);
  await new Promise((r) => setImmediate(r));
});

test('noteDemand 連打の間引き: 直近試行から1000ms未満は即時refreshを抑止する', async () => {
  const { metrics, calls, nowRef } = makeMetrics({ payloads: ['nope'] });
  metrics.noteDemand();
  assert.equal(calls.length, 1);
  // refresh() は in-flight 中なら同じ Promise を返すので、完了待ちに使える（新規spawnしない）。
  await metrics.refresh();
  assert.equal(metrics.get().stale, true);

  nowRef.t += 100;
  metrics.noteDemand();
  assert.equal(calls.length, 1);

  nowRef.t += 901;
  metrics.noteDemand();
  assert.equal(calls.length, 2);
  await metrics.refresh();
});

test('stop後はnoteDemandで再起動しない（stopped解除はstart再呼び出し）', async () => {
  let fetchCalled = 0;
  const { metrics, calls } = makeMetrics({
    payloads: [psJson()],
    fetchImpl: async () => {
      fetchCalled += 1;
      throw new Error('unused');
    },
  });
  metrics.start();
  metrics.stop();
  metrics.noteDemand();
  await new Promise((r) => setImmediate(r));
  assert.equal(calls.length, 0);
  assert.equal(fetchCalled, 0);
  assert.equal(metrics.get(), null);

  metrics.start();
  metrics.noteDemand();
  assert.equal(calls.length, 1);
  await metrics.refresh();
  metrics.stop();
});

test('需要なしでは timer tick が refresh しない', async () => {
  const { metrics, calls } = makeMetrics({ extra: { intervalMs: 500 } });
  metrics.start();
  metrics.start();
  await new Promise((r) => setTimeout(r, 560));
  assert.equal(calls.length, 0);
  metrics.stop();
});

test('需要切れ（30秒超過）では tick が refresh しない', async () => {
  const { metrics, calls, nowRef } = makeMetrics({ extra: { intervalMs: 500 } });
  metrics.noteDemand();
  await new Promise((r) => setImmediate(r));
  assert.equal(calls.length, 1);
  nowRef.t += 31000;
  metrics.start();
  await new Promise((r) => setTimeout(r, 560));
  assert.equal(calls.length, 1);
  metrics.stop();
});

test('in-flight 中は refresh を共有し重複起動しない', async () => {
  const nowRef = { t: T0 };
  const calls = [];
  let manualChild = null;
  const spawnImpl = (cmd, args, opts) => {
    calls.push({ cmd, args, opts });
    manualChild = fakeChild();
    return manualChild;
  };
  const metrics = createSystemMetrics({
    now: () => nowRef.t,
    spawnImpl,
    osModule: makeOs(2),
    fsModule: { statfsSync: () => ({}) },
    fetchImpl: async () => {
      throw new Error('unused');
    },
  });
  const p1 = metrics.refresh();
  const p2 = metrics.refresh();
  assert.equal(p1, p2);
  assert.equal(calls.length, 1);
  metrics.noteDemand();
  assert.equal(calls.length, 1);
  manualChild.stdout.emit('data', Buffer.from(psJson()));
  manualChild.emit('close', 0);
  const snap = await p1;
  assert.equal(snap.stale, false);
});

test('stop() で実行中 PowerShell 子プロセスを kill し、再 start できる', async () => {
  const { metrics, childs } = makeMetrics({ payloads: [{ manual: true }, psJson()] });
  const pending = metrics.refresh();
  metrics.stop();
  assert.equal(childs[0].killed, true);
  const snap = await pending;
  assert.equal(snap.stale, true);

  metrics.start();
  metrics.stop();
  const next = await metrics.refresh();
  assert.equal(next.stale, false);
});

test('stop() で実行中 fetch を abort する', async () => {
  let fetchSignal = null;
  const { metrics } = makeMetrics({
    payloads: [psJson({ lhmSensors: null })],
    fetchImpl: (url, opts) => {
      fetchSignal = opts.signal;
      return new Promise((resolve, reject) => {
        opts.signal.addEventListener('abort', () => {
          const err = new Error('aborted');
          err.name = 'AbortError';
          reject(err);
        });
      });
    },
  });
  const pending = metrics.refresh();
  for (let i = 0; i < 20 && !fetchSignal; i += 1) {
    // eslint-disable-next-line no-await-in-loop
    await new Promise((r) => setImmediate(r));
  }
  assert.ok(fetchSignal instanceof AbortSignal);
  metrics.stop();
  assert.equal(fetchSignal.aborted, true);
  const snap = await pending;
  assert.equal(snap.stale, false);
  assert.equal(snap.temps.available, false);
  assert.equal(snap.temps.errorCode, 'LHM_NOT_RUNNING');
});

test('get() は未取得時は null、invalidate で破棄され初回 0 値破棄もリセットされる', async () => {
  const zero = psJson({
    disk: { DiskReadBytesPerSec: 0, DiskWriteBytesPerSec: 5 },
    network: { BytesReceivedPerSec: 0, BytesSentPerSec: 5 },
  });
  const { metrics } = makeMetrics({ payloads: [zero, zero, zero] });
  assert.equal(metrics.get(), null);
  const first = await metrics.refresh();
  assert.equal(metrics.get(), first);
  const second = await metrics.refresh();
  assert.equal(second.disk.readBytesPerSec, 0);

  metrics.invalidate();
  assert.equal(metrics.get(), null);
  const third = await metrics.refresh();
  assert.equal(third.disk.readBytesPerSec, null);
  assert.equal(third.disk.writeBytesPerSec, 5);
});

test(
  '実 PowerShell（opt-in）: 形状と所要時間 < 3500ms',
  {
    skip:
      process.env.FUGU_METRICS_REAL_TEST === '1'
        ? false
        : 'FUGU_METRICS_REAL_TEST=1 のときだけ実 PowerShell を実行する',
  },
  async () => {
    const metrics = createSystemMetrics({ targetRoot: process.cwd() });
    const started = Date.now();
    const snap = await metrics.refresh();
    const elapsed = Date.now() - started;
    metrics.stop();
    assert.ok(elapsed < 3500, `elapsed=${elapsed}ms`);
    assert.equal(snap.stale, false);
    assert.equal(snap.errorCode, null);
    // 形状: memory/disk/network/temps（生のlhmSensorsはtempsへ写像される）等のキーがある。
    for (const key of ['host', 'cpu', 'memory', 'disk', 'network', 'process', 'temps']) {
      assert.ok(key in snap, `snapshot key missing: ${key}`);
    }
    assert.ok(snap.memory && typeof snap.memory === 'object');
    assert.ok(Number.isFinite(snap.memory.committedBytes) && snap.memory.committedBytes > 0);
    assert.ok(
      Number.isFinite(snap.memory.commitLimitBytes) && snap.memory.commitLimitBytes > 0,
    );
    assert.ok(Number.isFinite(snap.memory.totalBytes) && snap.memory.totalBytes > 0);
    assert.ok(Number.isFinite(snap.memory.usedBytes) && snap.memory.usedBytes > 0);
    assert.ok(snap.disk && typeof snap.disk === 'object');
    assert.ok('readBytesPerSec' in snap.disk && 'writeBytesPerSec' in snap.disk);
    assert.ok(snap.network && typeof snap.network === 'object');
    assert.ok('rxBytesPerSec' in snap.network && 'txBytesPerSec' in snap.network);
    assert.ok(snap.temps && typeof snap.temps === 'object');
    assert.deepEqual(Object.keys(snap.temps).sort(), [
      'available',
      'cpuC',
      'cpuPackageC',
      'errorCode',
      'gpuC',
      'motherboardC',
      'source',
    ]);
    assert.ok(['librehardwaremonitor-wmi', 'librehardwaremonitor-http', 'none'].includes(snap.temps.source));
    assert.ok([null, 'LHM_NOT_RUNNING', 'NO_SENSORS', 'LHM_INVALID'].includes(snap.temps.errorCode));
    assert.equal(typeof snap.temps.available, 'boolean');
    if (snap.temps.available) {
      assert.equal(snap.temps.errorCode, null);
    } else {
      assert.notEqual(snap.temps.errorCode, null);
    }
    assert.ok(snap.cpu.cores > 0);
  },
);

test('B-318 history: 正常refreshごとに古い→新しい順で蓄積しmaxPoints/intervalMsが付く', async () => {
  const osFake = makeOs(1);
  osFake.cpusData = [
    { model: 'Test CPU', times: { user: 0, nice: 0, sys: 0, idle: 0, irq: 0 } },
  ];
  const { metrics, nowRef } = makeMetrics({
    osFake,
    payloads: [psJson(), psJson(), psJson()],
    extra: { intervalMs: 7000 },
  });
  const first = await metrics.refresh();
  assert.equal(first.stale, false);
  assert.equal(first.history.maxPoints, 60);
  assert.equal(first.history.intervalMs, 7000);
  assert.deepEqual(first.history.points, [
    { at: new Date(T0).toISOString(), cpuPercent: 0, memoryPercent: 75 },
  ]);

  nowRef.t += 5000;
  osFake.cpusData = [
    { model: 'Test CPU', times: { user: 100, nice: 0, sys: 0, idle: 100, irq: 0 } },
  ];
  osFake.freememValue = 500;
  const second = await metrics.refresh();
  assert.deepEqual(second.history.points, [
    { at: new Date(T0).toISOString(), cpuPercent: 0, memoryPercent: 75 },
    { at: new Date(T0 + 5000).toISOString(), cpuPercent: 50, memoryPercent: 50 },
  ]);

  nowRef.t += 5000;
  osFake.cpusData = [
    { model: 'Test CPU', times: { user: 300, nice: 0, sys: 0, idle: 100, irq: 0 } },
  ];
  osFake.freememValue = 750;
  const third = await metrics.refresh();
  assert.equal(third.history.maxPoints, 60);
  assert.equal(third.history.intervalMs, 7000);
  assert.deepEqual(third.history.points, [
    { at: new Date(T0).toISOString(), cpuPercent: 0, memoryPercent: 75 },
    { at: new Date(T0 + 5000).toISOString(), cpuPercent: 50, memoryPercent: 50 },
    { at: new Date(T0 + 10000).toISOString(), cpuPercent: 100, memoryPercent: 25 },
  ]);
});

test('B-318 history: メモリ使用率が算出できない正常サンプルはmemoryPercent=nullで残る', async () => {
  const osFake = makeOs(1);
  osFake.totalmemValue = Number.NaN;
  osFake.freememValue = Number.POSITIVE_INFINITY;
  const { metrics } = makeMetrics({ osFake });
  const snap = await metrics.refresh();
  assert.equal(snap.stale, false);
  assert.deepEqual(snap.history.points, [
    { at: new Date(T0).toISOString(), cpuPercent: 0, memoryPercent: null },
  ]);
});

test('B-318 history: maxHistoryPoints超過で古い点が押し出され最新分のみ残る', async () => {
  const { metrics, nowRef } = makeMetrics({
    payloads: [psJson()],
    extra: { maxHistoryPoints: 3 },
  });
  for (let i = 0; i < 5; i += 1) {
    if (i > 0) {
      nowRef.t += 5000;
    }
    await metrics.refresh();
  }
  const snap = metrics.get();
  assert.equal(snap.history.maxPoints, 3);
  assert.equal(snap.history.points.length, 3);
  assert.deepEqual(
    snap.history.points.map((p) => p.at),
    [
      new Date(T0 + 10000).toISOString(),
      new Date(T0 + 15000).toISOString(),
      new Date(T0 + 20000).toISOString(),
    ],
  );
});

test('B-318 history: maxHistoryPoints境界クランプ（0→1・9999→360・不正→60）', async () => {
  const cases = [
    [0, 1],
    [9999, 360],
    ['invalid', 60],
    [Number.NaN, 60],
    [Number.POSITIVE_INFINITY, 60],
  ];
  for (const [input, expected] of cases) {
    const { metrics } = makeMetrics({ extra: { maxHistoryPoints: input } });
    const snap = await metrics.refresh();
    assert.equal(snap.history.maxPoints, expected, `input=${String(input)}`);
  }

  const { metrics, nowRef } = makeMetrics({ extra: { maxHistoryPoints: 0 } });
  await metrics.refresh();
  nowRef.t += 5000;
  const second = await metrics.refresh();
  assert.equal(second.history.points.length, 1);
  assert.equal(second.history.points[0].at, new Date(T0 + 5000).toISOString());
});

test('B-318 history: stale（PS失敗）では履歴が増えず既存履歴が保持される', async () => {
  const { metrics, nowRef } = makeMetrics({
    payloads: [psJson(), 'this is not json', psJson()],
  });
  const first = await metrics.refresh();
  assert.equal(first.history.points.length, 1);

  nowRef.t += 5000;
  const stale = await metrics.refresh();
  assert.equal(stale.stale, true);
  assert.equal(stale.history.maxPoints, 60);
  assert.equal(stale.history.intervalMs, 5000);
  assert.deepEqual(stale.history.points, first.history.points);
  assert.equal(stale.history.points.length, 1);

  nowRef.t += 5000;
  const third = await metrics.refresh();
  assert.equal(third.stale, false);
  assert.equal(third.history.points.length, 2);
  assert.equal(third.history.points[1].at, new Date(T0 + 10000).toISOString());

  const noPrev = makeMetrics({ payloads: ['nope'] });
  const snap = await noPrev.metrics.refresh();
  assert.equal(snap.stale, true);
  assert.deepEqual(snap.history.points, []);
  assert.equal(snap.history.maxPoints, 60);
  assert.equal(snap.history.intervalMs, 5000);
});

test('B-318 history: invalidateで履歴が空へリセットされる', async () => {
  const { metrics, nowRef } = makeMetrics({
    payloads: [psJson(), psJson(), psJson()],
  });
  await metrics.refresh();
  nowRef.t += 5000;
  const second = await metrics.refresh();
  assert.equal(second.history.points.length, 2);

  metrics.invalidate();
  assert.equal(metrics.get(), null);

  nowRef.t += 5000;
  const third = await metrics.refresh();
  assert.deepEqual(third.history.points, [
    { at: new Date(T0 + 10000).toISOString(), cpuPercent: 0, memoryPercent: 75 },
  ]);

  const failing = makeMetrics({ payloads: [psJson(), 'nope', psJson()] });
  await failing.metrics.refresh();
  failing.metrics.invalidate();
  const stale = await failing.metrics.refresh();
  assert.equal(stale.stale, true);
  assert.deepEqual(stale.history.points, []);
});

test('B-318 history: 返却snapshotの外部push/要素変更が内部履歴へ影響しない', async () => {
  const { metrics, nowRef } = makeMetrics({
    payloads: [psJson(), psJson(), 'nope'],
  });
  const first = await metrics.refresh();
  first.history.points.push({ at: 'fake', cpuPercent: 999, memoryPercent: 999 });
  first.history.points[0].cpuPercent = 999;
  first.history.points[0].memoryPercent = 999;
  first.history.points[0].at = 'fake';
  metrics.get().history.points.push({ at: 'fake2', cpuPercent: 999, memoryPercent: 999 });
  metrics.get().history.points[0].cpuPercent = 888;

  nowRef.t += 5000;
  const second = await metrics.refresh();
  const pristine = [
    { at: new Date(T0).toISOString(), cpuPercent: 0, memoryPercent: 75 },
    { at: new Date(T0 + 5000).toISOString(), cpuPercent: 0, memoryPercent: 75 },
  ];
  assert.deepEqual(second.history.points, pristine);

  second.history.points.push({ at: 'fake', cpuPercent: 999, memoryPercent: 999 });
  second.history.points[0].cpuPercent = 999;
  second.history.points[0].memoryPercent = 999;
  const stale = await metrics.refresh();
  assert.equal(stale.stale, true);
  assert.deepEqual(stale.history.points, pristine);
});
