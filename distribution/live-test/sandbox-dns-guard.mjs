// B-243a Gate 2B: In-process Node.js DNS guard loaded via `--import`.
// Blocks all DNS resolution outside localhost / 127.0.0.1 / ::1 with immediate ENOTFOUND
// so requests never reach Windows Dnscache (svchost.exe) or external resolvers.

import { createRequire, syncBuiltinESMExports } from "node:module";
import dns from "node:dns";
import dnsPromises from "node:dns/promises";

const require = createRequire(import.meta.url);
const cjsDns = require("node:dns");
const cjsDnsPromises = require("node:dns/promises");

const ALLOWED_HOSTS = new Set(["localhost", "127.0.0.1", "::1"]);

function normalizeHost(hostname) {
  if (typeof hostname !== "string") return "";
  return hostname.trim().toLowerCase();
}

function isAllowedHost(hostname) {
  return ALLOWED_HOSTS.has(normalizeHost(hostname));
}

function makeEnotfound(hostname, syscall = "getaddrinfo") {
  const err = new Error(
    `${syscall} ENOTFOUND ${String(hostname ?? "")} (blocked by B-243a sandbox-dns-guard)`
  );
  err.code = "ENOTFOUND";
  err.errno = -3008;
  err.syscall = syscall;
  err.hostname = String(hostname ?? "");
  return err;
}

function resolveLocalLookup(hostname, options) {
  const host = normalizeHost(hostname);
  if (!ALLOWED_HOSTS.has(host)) {
    return { error: makeEnotfound(hostname, "getaddrinfo") };
  }
  let family = 0;
  let all = false;
  if (typeof options === "number") {
    family = options;
  } else if (options && typeof options === "object") {
    family = Number(options.family || 0);
    all = Boolean(options.all);
  }

  if (host === "127.0.0.1") {
    if (family === 6) return { error: makeEnotfound(hostname, "getaddrinfo") };
    const entry = { address: "127.0.0.1", family: 4 };
    return all ? { all: true, value: [entry] } : { all: false, address: entry.address, family: entry.family };
  }

  if (host === "::1") {
    if (family === 4) return { error: makeEnotfound(hostname, "getaddrinfo") };
    const entry = { address: "::1", family: 6 };
    return all ? { all: true, value: [entry] } : { all: false, address: entry.address, family: entry.family };
  }

  // host === "localhost"
  if (family === 6) {
    const entry = { address: "::1", family: 6 };
    return all ? { all: true, value: [entry] } : { all: false, address: entry.address, family: entry.family };
  }
  if (family === 4) {
    const entry = { address: "127.0.0.1", family: 4 };
    return all ? { all: true, value: [entry] } : { all: false, address: entry.address, family: entry.family };
  }
  if (all) {
    return {
      all: true,
      value: [
        { address: "127.0.0.1", family: 4 },
        { address: "::1", family: 6 },
      ],
    };
  }
  return { all: false, address: "127.0.0.1", family: 4 };
}

function guardedLookup(hostname, options, callback) {
  let opts = options;
  let cb = callback;
  if (typeof options === "function") {
    cb = options;
    opts = {};
  }
  if (typeof cb !== "function") {
    throw new TypeError("The \"callback\" argument must be of type function.");
  }
  const result = resolveLocalLookup(hostname, opts);
  queueMicrotask(() => {
    if (result.error) {
      cb(result.error);
    } else if (result.all) {
      cb(null, result.value);
    } else {
      cb(null, result.address, result.family);
    }
  });
}

async function guardedPromisesLookup(hostname, options) {
  const result = resolveLocalLookup(hostname, options);
  if (result.error) {
    throw result.error;
  }
  if (result.all) {
    return result.value;
  }
  return { address: result.address, family: result.family };
}

function resolveLocalRecords(method, hostname, rrtypeOrOptions) {
  const host = normalizeHost(hostname);
  if (!ALLOWED_HOSTS.has(host)) {
    return { error: makeEnotfound(hostname, method) };
  }
  const wantTtl =
    Boolean(rrtypeOrOptions && typeof rrtypeOrOptions === "object" && rrtypeOrOptions.ttl);

  if (method === "resolve4") {
    if (host === "::1") return { error: makeEnotfound(hostname, method) };
    return { value: wantTtl ? [{ address: "127.0.0.1", ttl: 0 }] : ["127.0.0.1"] };
  }
  if (method === "resolve6") {
    if (host === "127.0.0.1") return { error: makeEnotfound(hostname, method) };
    return { value: wantTtl ? [{ address: "::1", ttl: 0 }] : ["::1"] };
  }
  if (method === "resolve") {
    const rrtype = typeof rrtypeOrOptions === "string" ? rrtypeOrOptions.toUpperCase() : "A";
    if (rrtype === "A") {
      if (host === "::1") return { error: makeEnotfound(hostname, method) };
      return { value: ["127.0.0.1"] };
    }
    if (rrtype === "AAAA") {
      if (host === "127.0.0.1") return { error: makeEnotfound(hostname, method) };
      return { value: ["::1"] };
    }
    return { error: makeEnotfound(hostname, method) };
  }
  if (method === "reverse") {
    if (host === "127.0.0.1" || host === "::1") {
      return { value: ["localhost"] };
    }
    return { error: makeEnotfound(hostname, method) };
  }
  // All other record types (ANY, CNAME, MX, NAPTR, NS, PTR, SOA, SRV, TXT, CAA)
  // never query external DNS in sandbox mode.
  return { error: makeEnotfound(hostname, method) };
}

function makeCallbackResolver(method) {
  return function guardedResolve(hostname, arg2, arg3) {
    let opts = undefined;
    let cb = arg3;
    if (typeof arg2 === "function") {
      cb = arg2;
    } else {
      opts = arg2;
    }
    if (typeof cb !== "function") {
      throw new TypeError("The \"callback\" argument must be of type function.");
    }
    const result = resolveLocalRecords(method, hostname, opts);
    queueMicrotask(() => {
      if (result.error) cb(result.error);
      else cb(null, result.value);
    });
  };
}

function makePromiseResolver(method) {
  return async function guardedPromisesResolve(hostname, opts) {
    const result = resolveLocalRecords(method, hostname, opts);
    if (result.error) throw result.error;
    return result.value;
  };
}

function guardedLookupService(address, port, callback) {
  const cb = callback;
  if (typeof cb !== "function") {
    throw new TypeError("The \"callback\" argument must be of type function.");
  }
  const host = normalizeHost(address);
  queueMicrotask(() => {
    if (host === "127.0.0.1" || host === "::1") {
      cb(null, "localhost", String(port ?? ""));
    } else {
      cb(makeEnotfound(address, "getnameinfo"));
    }
  });
}

async function guardedPromisesLookupService(address, port) {
  const host = normalizeHost(address);
  if (host === "127.0.0.1" || host === "::1") {
    return { hostname: "localhost", service: String(port ?? "") };
  }
  throw makeEnotfound(address, "getnameinfo");
}

const RESOLVE_METHODS = [
  "resolve",
  "resolve4",
  "resolve6",
  "resolveAny",
  "resolveCaa",
  "resolveCname",
  "resolveMx",
  "resolveNaptr",
  "resolveNs",
  "resolvePtr",
  "resolveSoa",
  "resolveSrv",
  "resolveTxt",
  "reverse",
];

function patchCallbackTarget(target) {
  if (!target) return;
  if (typeof target.lookup === "function") {
    target.lookup = guardedLookup;
  }
  if (typeof target.lookupService === "function") {
    target.lookupService = guardedLookupService;
  }
  for (const method of RESOLVE_METHODS) {
    if (typeof target[method] === "function") {
      target[method] = makeCallbackResolver(method);
    }
  }
}

function patchPromiseTarget(target) {
  if (!target) return;
  if (typeof target.lookup === "function") {
    target.lookup = guardedPromisesLookup;
  }
  if (typeof target.lookupService === "function") {
    target.lookupService = guardedPromisesLookupService;
  }
  for (const method of RESOLVE_METHODS) {
    if (typeof target[method] === "function") {
      target[method] = makePromiseResolver(method);
    }
  }
}

// Patch both ESM and CJS views of node:dns and node:dns/promises
patchCallbackTarget(cjsDns);
patchCallbackTarget(dns);
patchPromiseTarget(cjsDnsPromises);
patchPromiseTarget(dnsPromises);
if (cjsDns.promises) patchPromiseTarget(cjsDns.promises);
if (dns.promises) patchPromiseTarget(dns.promises);

// Patch Resolver prototypes (callback & promises)
if (cjsDns.Resolver && cjsDns.Resolver.prototype) {
  patchCallbackTarget(cjsDns.Resolver.prototype);
}
if (dns.Resolver && dns.Resolver.prototype) {
  patchCallbackTarget(dns.Resolver.prototype);
}
if (cjsDnsPromises.Resolver && cjsDnsPromises.Resolver.prototype) {
  patchPromiseTarget(cjsDnsPromises.Resolver.prototype);
}
if (dnsPromises.Resolver && dnsPromises.Resolver.prototype) {
  patchPromiseTarget(dnsPromises.Resolver.prototype);
}

// Fail-loud: a failed ESM/CJS export sync must abort startup, never silently leave
// the unpatched (real-DNS) exports reachable from ESM views of node:dns.
syncBuiltinESMExports();

// Self-verification: the guarded implementations must be the ones actually installed
// on both the ESM and CJS views, and the guard must block non-local hosts while
// still allowing loopback resolution. Any mismatch aborts startup loudly.
if (dns.lookup !== guardedLookup || cjsDns.lookup !== guardedLookup) {
  throw new Error("sandbox-dns-guard: node:dns lookup patch not applied after syncBuiltinESMExports()");
}
if (dnsPromises.lookup !== guardedPromisesLookup || cjsDnsPromises.lookup !== guardedPromisesLookup) {
  throw new Error("sandbox-dns-guard: node:dns/promises lookup patch not applied after syncBuiltinESMExports()");
}
if (typeof dns.resolve4 !== "function" || typeof cjsDns.resolve4 !== "function") {
  throw new Error("sandbox-dns-guard: node:dns resolve4 patch not applied after syncBuiltinESMExports()");
}
const selfProbeResolve = resolveLocalRecords("resolve4", "example.invalid", undefined);
if (!selfProbeResolve.error) {
  throw new Error("sandbox-dns-guard: node:dns resolve4 did not block non-local host in self-verification probe");
}
const selfProbeBlocked = resolveLocalLookup("example.invalid", {});
if (!selfProbeBlocked.error) {
  throw new Error("sandbox-dns-guard: non-local host was not blocked by self-verification probe");
}
const selfProbeLocal = resolveLocalLookup("127.0.0.1", {});
if (selfProbeLocal.error) {
  throw new Error("sandbox-dns-guard: loopback host was incorrectly blocked by self-verification probe");
}

export { isAllowedHost, makeEnotfound };
