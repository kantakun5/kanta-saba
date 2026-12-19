import { spawn } from "node:child_process";
import { mkdtempSync, writeFileSync, mkdirSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";

const args = Object.fromEntries(
  process.argv.slice(2).map((a) => {
    const i = a.indexOf("=");
    return i === -1 ? [a.replace(/^--/, ""), "true"] : [a.slice(2, i), a.slice(i + 1)];
  })
);
const baseUrl = (args.baseUrl || "https://knt5.com").replace(/\/+$/, "");
const outDir = args.outDir;
if (!outDir) {
  console.error("usage: node kantalab-e2e-b292.mjs --baseUrl=... --outDir=<dir> [--repoMode=...]");
  process.exit(2);
}
mkdirSync(outDir, { recursive: true });
writeFileSync(join(outDir, "e2e-result.json"), JSON.stringify({ baseUrl, ok: false, phase: "starting" }, null, 2));

const EXPECTED = {
  gacha: { id: "feat-gacha-held-ticket-floating-reveal", shots: 9, anims: 2, images: 7 },
  enchant: { id: "feat-qol-enchant-anvil-showcase", shots: 3, anims: 2, images: 1 },
  assist: { id: "feat-qol-player-assist-showcase", shots: 5, anims: 2, images: 3 },
  world: { id: "feat-qol-world-build-showcase", shots: 6, anims: 4, images: 2 },
  survival: { id: "feat-qol-survival-fun-showcase", shots: 7, anims: 3, images: 4 },
  server: { id: "feat-qol-server-utility-showcase", shots: 4, anims: 1, images: 3 },
};

let catalog = null;
try {
  const r = await fetch(`${baseUrl}/api/lab/catalog`);
  if (!r.ok) throw new Error(`catalog HTTP ${r.status}`);
  catalog = await r.json();
} catch (err) {
  console.error(`catalog fetch failed: ${err.message}`);
  process.exit(2);
}
const feats = catalog.features || [];
const byId = Object.fromEntries(feats.map((f, idx) => [f.id, { ...f, _index: idx }]));
const featureTitles = {};
for (const [key, exp] of Object.entries(EXPECTED)) {
  const f = byId[exp.id];
  if (!f) {
    console.error(`missing feature ${exp.id} in catalog`);
    process.exit(2);
  }
  featureTitles[key] = f.title;
}

const chromePath = "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe";
const debugPort = Number(args.port || 9232);
const profileDir = mkdtempSync(join(tmpdir(), "kantalab-e2e-b292-"));
const chrome = spawn(
  chromePath,
  [
    "--headless=new",
    "--disable-gpu",
    "--hide-scrollbars",
    "--no-first-run",
    "--no-default-browser-check",
    "--remote-allow-origins=*",
    `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profileDir}`,
    "about:blank",
  ],
  { stdio: "ignore" }
);

const sleep = (ms) => delay(ms);
async function waitForJson(url, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const r = await fetch(url);
      if (r.ok) return await r.json();
    } catch {}
    await sleep(200);
  }
  throw new Error(`timeout waiting for ${url}`);
}

class CDP {
  constructor(ws) {
    this.ws = ws;
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = new Map();
    ws.addEventListener("message", (ev) => {
      const msg = JSON.parse(String(ev.data));
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) reject(new Error(JSON.stringify(msg.error)));
        else resolve(msg.result);
      } else if (msg.method) {
        for (const fn of this.listeners.get(msg.method) || []) fn(msg.params || {});
      }
    });
  }
  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
  on(method, fn) {
    if (!this.listeners.has(method)) this.listeners.set(method, []);
    this.listeners.get(method).push(fn);
  }
  once(method) {
    return new Promise((resolve) => {
      const fn = (params) => {
        const arr = this.listeners.get(method) || [];
        this.listeners.set(method, arr.filter((x) => x !== fn));
        resolve(params);
      };
      this.on(method, fn);
    });
  }
}

const results = {
  baseUrl,
  repoMode: args.repoMode || "unspecified",
  startedAt: new Date().toISOString(),
  consoleErrors: [],
  pageErrors: [],
  failedRequests: [],
  httpErrors: [],
  ignoredFaviconErrors: [],
  checks: {},
  apiCatalog: {
    status: 200,
    version: catalog.catalog_version,
    featureCount: feats.length,
    topFeatureIds: feats.slice(0, 6).map((f) => f.id),
    features: {},
  },
};
for (const [key, exp] of Object.entries(EXPECTED)) {
  const f = byId[exp.id];
  results.apiCatalog.features[key] = {
    index: f._index,
    id: f.id,
    title: f.title,
    play: f.play,
    date: f.implemented_date,
    shots: (f.screenshots || []).length,
    kinds: (f.screenshots || []).map((s) => s.kind),
    captions: (f.screenshots || []).map((s) => s.caption),
    related: f.related_commands,
  };
}

let cdp;
let targetId;
try {
  const version = await waitForJson(`http://127.0.0.1:${debugPort}/json/version`);
  results.browser = version.Browser;
  const targetResp = await fetch(`http://127.0.0.1:${debugPort}/json/new?about:blank`, { method: "PUT" });
  const target = await targetResp.json();
  targetId = target.id;
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    ws.addEventListener("open", resolve, { once: true });
    ws.addEventListener("error", reject, { once: true });
  });
  cdp = new CDP(ws);

  await cdp.send("Page.enable");
  await cdp.send("Runtime.enable");
  await cdp.send("Network.enable");
  await cdp.send("Log.enable");

  const isFavicon = (url) => typeof url === "string" && /\/favicon\.ico(?:\?|$)/.test(url);
  cdp.on("Runtime.consoleAPICalled", (p) => {
    if (p.type === "error") {
      const text = p.args.map((a) => a.value || a.description || "").join(" ");
      if (/favicon\.ico/.test(text)) results.ignoredFaviconErrors.push(text);
      else results.consoleErrors.push(text);
    }
  });
  cdp.on("Runtime.exceptionThrown", (p) => results.pageErrors.push(p.exceptionDetails?.text || "exception"));
  cdp.on("Log.entryAdded", (p) => {
    if (p.entry?.level === "error") {
      const text = p.entry.text || "log error";
      if (isFavicon(p.entry.url) || /favicon\.ico/.test(text)) results.ignoredFaviconErrors.push(text);
      else results.consoleErrors.push(text);
    }
  });
  cdp.on("Network.responseReceived", (p) => {
    if (p.response?.status >= 400) {
      if (isFavicon(p.response.url)) results.ignoredFaviconErrors.push(`${p.response.status} ${p.response.url}`);
      else results.httpErrors.push(`${p.response.status} ${p.response.url}`);
    }
  });
  cdp.on("Network.loadingFailed", (p) => {
    if (!p.canceled && !/favicon/i.test(p.type || "")) results.failedRequests.push(`${p.errorText} ${p.type || ""}`);
  });

  async function evaluate(expression) {
    const r = await cdp.send("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true });
    if (r.exceptionDetails) throw new Error(`evaluate failed: ${r.exceptionDetails.text}`);
    return r.result?.value;
  }
  async function waitFor(expression, timeoutMs = 20000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      try {
        if (await evaluate(expression)) return true;
      } catch {}
      await sleep(250);
    }
    return false;
  }
  async function navigate(url) {
    const loaded = cdp.once("Page.loadEventFired");
    await cdp.send("Page.navigate", { url });
    await Promise.race([loaded, sleep(15000)]);
  }
  async function screenshot(name) {
    const r = await cdp.send("Page.captureScreenshot", { format: "png", fromSurface: true });
    writeFileSync(join(outDir, name), Buffer.from(r.data, "base64"));
  }
  async function setViewport(width, height, mobile = false) {
    await cdp.send("Emulation.setDeviceMetricsOverride", {
      width,
      height,
      deviceScaleFactor: 1,
      mobile,
      screenWidth: width,
      screenHeight: height,
    });
  }
  const titlesJson = JSON.stringify(featureTitles);
  async function pageSnapshot() {
    return evaluate(`(() => {
      const titles = ${titlesJson};
      const cards = Array.from(document.querySelectorAll('.feature-card'));
      const imgs = Array.from(document.images);
      const mediaImgs = imgs.filter((i) => (i.currentSrc || i.src || '').includes('/api/lab/media/'));
      const top3 = cards.slice(0, 3).map((c) => ({
        title: c.querySelector('h3')?.textContent || '',
        badge: c.querySelector('.feature-thumb-badge')?.textContent || '',
        pillTexts: Array.from(c.querySelectorAll('.pill')).map((p) => p.textContent || ''),
        dateLabel: c.querySelector('.feat-date-label')?.textContent || '',
        summary: c.querySelector('p')?.textContent || '',
        firstImgLoaded: (() => { const i = c.querySelector('img'); return !!i && i.complete && i.naturalWidth > 0; })(),
      }));
      const indexByKey = {};
      for (const [k, t] of Object.entries(titles)) {
        indexByKey[k] = cards.findIndex((c) => (c.querySelector('h3')?.textContent || '') === t);
      }
      const grid = document.querySelector('.feature-grid');
      const gridColumns = grid ? getComputedStyle(grid).gridTemplateColumns.split(' ').filter(Boolean).length : null;
      return {
        title: document.title,
        cardCount: cards.length,
        gridColumns,
        top3,
        indexByKey,
        brokenImages: imgs.filter((i) => i.complete && i.naturalWidth === 0).map((i) => i.src),
        mediaImageCount: mediaImgs.length,
        scrollWidth: document.documentElement.scrollWidth,
        innerWidth: window.innerWidth,
        horizontalOverflow: Math.max(0, document.documentElement.scrollWidth - window.innerWidth),
      };
    })()`);
  }
  async function openDrawerByTitle(title) {
    const t = JSON.stringify(title);
    return evaluate(`(() => {
      const card = Array.from(document.querySelectorAll('.feature-card')).find((c) => (c.querySelector('h3')?.textContent || '') === ${t});
      const body = card?.querySelector('.feature-card-body');
      if (!body) return false;
      body.click();
      return true;
    })()`);
  }
  async function drawerInfo() {
    return evaluate(`(() => {
      const panel = document.getElementById('drawerPanel');
      const imgs = Array.from(panel?.querySelectorAll('img') || []);
      const thumbs = Array.from(panel?.querySelectorAll('.drawer-gallery-thumb') || []);
      return {
        hidden: document.getElementById('detailDrawer')?.hidden,
        title: document.getElementById('drawerTitle')?.textContent || '',
        galleryHeading: panel?.querySelector('.drawer-gallery h3')?.textContent || '',
        thumbnailCount: thumbs.length,
        imageCount: imgs.length,
        brokenImages: imgs.filter((i) => i.complete && i.naturalWidth === 0).map((i) => i.src),
        caption: panel?.querySelector('.drawer-gallery-caption')?.textContent || '',
        panelTextHead: (panel?.innerText || '').slice(0, 900),
      };
    })()`);
  }
  async function verifyAllThumbnails(expectedCount) {
    return evaluate(`(async () => {
      const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
      const panel = document.getElementById('drawerPanel');
      const thumbs = Array.from(panel?.querySelectorAll('.drawer-gallery-thumb') || []);
      const seenCaptions = new Set();
      const seenSrcs = new Set();
      let loaded = 0;
      const failures = [];
      const stageImg = () => panel?.querySelector('.drawer-gallery-stage img.drawer-gallery-img, .drawer-gallery-stage img');
      const prev0 = stageImg();
      let prevSrc = prev0 ? (prev0.currentSrc || prev0.src || '') : '';
      for (let i = 0; i < thumbs.length; i += 1) {
        const btn = thumbs[i];
        btn.click();
        const expectChange = i > 0;
        const deadline = Date.now() + 4000;
        let ok = false;
        while (Date.now() < deadline) {
          const img = stageImg();
          const src = img ? (img.currentSrc || img.src || '') : '';
          if (img && img.complete && img.naturalWidth > 0 && (!expectChange || src !== prevSrc)) { ok = true; break; }
          await sleep(80);
        }
        const img = stageImg();
        const cap = panel?.querySelector('.drawer-gallery-caption')?.textContent || '';
        const src = img ? (img.currentSrc || img.src || '') : '';
        if (ok) loaded += 1;
        else failures.push(i + 1);
        if (cap) seenCaptions.add(cap);
        if (src) seenSrcs.add(src);
        prevSrc = src;
      }
      return {
        expectedCount: ${expectedCount},
        thumbnailCount: thumbs.length,
        loaded,
        distinctCaptionCount: seenCaptions.size,
        distinctSrcCount: seenSrcs.size,
        failures,
      };
    })()`);
  }
  async function lightboxSnapshot() {
    return evaluate(`(() => {
      const box = document.getElementById('mediaLightbox');
      const img = box?.querySelector('img');
      const pill = box?.querySelector('.lightbox-head .pill');
      return {
        hidden: box?.hidden,
        hasImg: !!img,
        src: img?.currentSrc || img?.src || '',
        imgW: img?.naturalWidth || 0,
        imgH: img?.naturalHeight || 0,
        caption: box?.querySelector('#lightboxCaption')?.textContent || '',
        badge: pill?.textContent || '',
      };
    })()`);
  }
  async function traverseLightbox(expectedCount) {
    return evaluate(`(async () => {
      const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
      const box = document.getElementById('mediaLightbox');
      const seenBadges = [];
      const seenSrcs = new Set();
      const failures = [];
      let loaded = 0;
      let prevSrc = '';
      const read = async (idx) => {
        let img = box?.querySelector('img');
        const deadline = Date.now() + 4000;
        while (Date.now() < deadline) {
          img = box?.querySelector('img');
          const src = img ? (img.currentSrc || img.src || '') : '';
          if (img && img.complete && img.naturalWidth > 0 && (idx === 1 || src !== prevSrc)) break;
          await sleep(80);
        }
        img = box?.querySelector('img');
        const src = img ? (img.currentSrc || img.src || '') : '';
        const ok = !!(img && img.complete && img.naturalWidth > 0 && (idx === 1 || src !== prevSrc));
        if (ok) loaded += 1; else failures.push(idx);
        if (src) { seenSrcs.add(src); prevSrc = src; }
        seenBadges.push(box?.querySelector('.lightbox-head .pill')?.textContent || '');
      };
      await read(1);
      for (let step = 1; step < ${expectedCount}; step += 1) {
        const btn = Array.from(box.querySelectorAll('.lightbox-nav button')).find((b) => /次へ/.test(b.textContent || ''));
        if (!btn) { failures.push('missing-next'); break; }
        btn.click();
        await read(step + 1);
      }
      return {
        expectedCount: ${expectedCount},
        loaded,
        distinctSrcCount: seenSrcs.size,
        failures,
        firstBadge: seenBadges[0] || '',
        lastBadge: seenBadges[seenBadges.length - 1] || '',
        badgeCount: seenBadges.length,
      };
    })()`);
  }
  async function closeOverlays() {
    await evaluate(`(() => {
      const lb = document.querySelector('#mediaLightbox .lightbox-close-btn');
      if (lb && !document.getElementById('mediaLightbox')?.hidden) lb.click();
      return true;
    })()`);
    await sleep(200);
    await evaluate(`(() => {
      const d = document.getElementById('detailDrawer');
      if (d && !d.hidden) {
        const btns = Array.from(d.querySelectorAll('.drawer-head button'));
        const close = btns.find((b) => /✕|×|閉じる/.test(b.textContent || '') || /閉じる/.test(b.getAttribute('aria-label') || '')) || btns[0];
        if (close) close.click();
      }
      return true;
    })()`);
    await sleep(250);
  }

  // ---------- Desktop ----------
  await setViewport(1440, 900, false);
  await navigate(`${baseUrl}/progress/`);
  const desktopReady = await waitFor(`(() => {
    const titles = Object.values(${titlesJson});
    const hs = Array.from(document.querySelectorAll('.feature-card h3')).map((h) => h.textContent || '');
    return titles.every((t) => hs.includes(t));
  })()`);
  await sleep(2200);
  results.checks.desktopReady = desktopReady;
  results.checks.desktop = await pageSnapshot();
  await screenshot("kantalab-desktop-home-top.png");
  await evaluate(`(() => { const grid = document.querySelector('.feature-grid'); if (grid) { const y = grid.getBoundingClientRect().top + window.scrollY - 88; window.scrollTo(0, Math.max(0, y)); } return true; })()`);
  await sleep(500);
  await waitFor(`(() => { const cards = Array.from(document.querySelectorAll('.feature-card')).slice(0, 3); return cards.length === 3 && cards.every((c) => { const i = c.querySelector('img'); return !!i && i.complete && i.naturalWidth > 0; }); })()`, 15000);
  await sleep(500);
  results.checks.desktopCards = await pageSnapshot();
  await screenshot("kantalab-desktop-home-cards.png");
  await evaluate(`window.scrollTo(0, 0); true`);

  results.checks.drawers = {};
  for (const [key, exp] of Object.entries(EXPECTED)) {
    const title = featureTitles[key];
    const opened = await openDrawerByTitle(title);
    const ready = await waitFor(`!document.getElementById('detailDrawer')?.hidden && (document.getElementById('drawerTitle')?.textContent || '') === ${JSON.stringify(title)}`);
    await sleep(900);
    const info = await drawerInfo();
    const allThumbs = await verifyAllThumbnails(exp.shots);
    await evaluate(`(() => { const t = document.querySelector('#drawerPanel .drawer-gallery-thumb'); if (t) t.click(); return true; })()`);
    await sleep(300);
    await evaluate(`(() => { const d = document.getElementById('detailDrawer'); const panel = document.getElementById('drawerPanel'); if (panel) panel.scrollTop = 0; return true; })()`);
    await sleep(250);
    await screenshot(`kantalab-desktop-drawer-${key}.png`);

    const lbOpened = await evaluate(`(() => {
      const stage = document.querySelector('#drawerPanel .drawer-gallery-stage');
      if (!stage) return false;
      stage.click();
      return true;
    })()`);
    await sleep(600);
    const first = await lightboxSnapshot();
    await screenshot(`kantalab-desktop-lightbox-${key}-first.png`);
    const traversal = await traverseLightbox(exp.shots);
    await sleep(400);
    const last = await lightboxSnapshot();
    await screenshot(`kantalab-desktop-lightbox-${key}-last.png`);
    await closeOverlays();

    results.checks.drawers[key] = {
      opened,
      ready,
      info,
      allThumbs,
      lbOpened,
      lightboxFirst: first,
      lightboxTraversal: traversal,
      lightboxLast: last,
    };
  }

  // ---------- Animations view ----------
  const animTabClicked = await evaluate(`(() => {
    const btn = Array.from(document.querySelectorAll('#viewTabs button')).find((b) => (b.textContent || '').includes('アニメーション一覧'));
    if (!btn) return false;
    btn.click();
    return true;
  })()`);
  await sleep(2500);
  results.checks.animTabClicked = animTabClicked;
  await evaluate(`(() => {
    const h = Array.from(document.querySelectorAll('.anim-media-section h2')).find((x) => (x.textContent || '').includes('その他のモーション'));
    if (h) { const y = h.getBoundingClientRect().top + window.scrollY - 90; window.scrollTo(0, Math.max(0, y)); }
    return true;
  })()`);
  await sleep(1200);
  await screenshot("kantalab-desktop-animations-top.png");
  const animationCaptions = [];
  for (const key of Object.keys(EXPECTED)) {
    const f = results.apiCatalog.features[key];
    for (let i = 0; i < f.kinds.length; i += 1) {
      if (f.kinds[i] === "animation") animationCaptions.push(f.captions[i]);
    }
  }
  results.checks.animView = await evaluate(`(async () => {
    const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
    const sec = document.querySelector('.anim-media-section');
    const heading = sec?.querySelector('h2');
    const cards = Array.from(sec?.querySelectorAll('.anim-media-card') || []);
    const wanted = ${JSON.stringify(animationCaptions)};
    const matchCards = cards.filter((c) => {
      const t = c.querySelector('.anim-media-title')?.textContent || c.innerText || '';
      return wanted.some((w) => t === w || t.includes(w));
    });
    let loadedMatches = 0;
    for (const c of matchCards) {
      c.scrollIntoView({ block: 'center' });
      const img = c.querySelector('img');
      const deadline = Date.now() + 2500;
      while (Date.now() < deadline) {
        if (img && img.complete && img.naturalWidth > 0) { loadedMatches += 1; break; }
        await sleep(80);
      }
    }
    const imgs = Array.from(sec?.querySelectorAll('img') || []);
    return {
      headingText: heading?.textContent || '',
      totalMediaCards: cards.length,
      matchedWantedCount: matchCards.length,
      wantedCount: wanted.length,
      loadedMatches,
      brokenImages: imgs.filter((i) => i.complete && i.naturalWidth === 0).map((i) => i.src),
      horizontalOverflow: Math.max(0, document.documentElement.scrollWidth - window.innerWidth),
    };
  })()`);
  await sleep(600);
  await screenshot("kantalab-desktop-animations.png");
  // B-292 のアニメーションカード（先頭2本）を個別に画面中央へスクロールして証跡撮影
  const b292AnimCaptions = (results.apiCatalog.features.gacha?.captions || []).filter(
    (_c, i) => results.apiCatalog.features.gacha?.kinds?.[i] === "animation"
  );
  for (let i = 0; i < b292AnimCaptions.length; i += 1) {
    const scrolled = await evaluate(`(() => {
      const cap = ${JSON.stringify(b292AnimCaptions[i])};
      const cards = Array.from(document.querySelectorAll('.anim-media-section .anim-media-card'));
      const target = cards.find((c) => {
        const t = c.querySelector('.anim-media-title')?.textContent || c.innerText || '';
        return t === cap || t.includes(cap);
      });
      if (!target) return false;
      target.scrollIntoView({ block: 'center' });
      return true;
    })()`);
    await sleep(1200);
    if (scrolled) await screenshot(`kantalab-desktop-animations-b292-${i + 1}.png`);
  }

  // ---------- Mobile ----------
  await setViewport(390, 844, true);
  await navigate(`${baseUrl}/progress/`);
  const mobileReady = await waitFor(`(() => {
    const titles = Object.values(${titlesJson});
    const hs = Array.from(document.querySelectorAll('.feature-card h3')).map((h) => h.textContent || '');
    return titles.every((t) => hs.includes(t));
  })()`);
  await sleep(1800);
  results.checks.mobileReady = mobileReady;
  results.checks.mobile = await pageSnapshot();
  await screenshot("kantalab-mobile-home-top.png");
  await evaluate(`(() => { const grid = document.querySelector('.feature-grid'); if (grid) { const y = grid.getBoundingClientRect().top + window.scrollY - 72; window.scrollTo(0, Math.max(0, y)); } return true; })()`);
  await sleep(500);
  await waitFor(`(() => { const cards = Array.from(document.querySelectorAll('.feature-card')).slice(0, 3); return cards.length === 3 && cards.every((c) => { const i = c.querySelector('img'); return !!i && i.complete && i.naturalWidth > 0; }); })()`, 15000);
  await sleep(500);
  results.checks.mobileCards = await pageSnapshot();
  await screenshot("kantalab-mobile-home-cards.png");
  results.checks.mobileDrawers = {};
  for (const [key, exp] of Object.entries(EXPECTED)) {
    const mOpened = await openDrawerByTitle(featureTitles[key]);
    const mReady = await waitFor(`!document.getElementById('detailDrawer')?.hidden && (document.getElementById('drawerTitle')?.textContent || '') === ${JSON.stringify(featureTitles[key])}`);
    await sleep(700);
    const mInfo = await drawerInfo();
    if (key === "gacha") await screenshot("kantalab-mobile-drawer-gacha.png");
    if (key === "enchant") await screenshot("kantalab-mobile-drawer-enchant.png");
    results.checks.mobileDrawers[key] = { opened: mOpened, ready: mReady, info: mInfo };
    await closeOverlays();
  }

  results.finishedAt = new Date().toISOString();
  const drawersOk = Object.entries(EXPECTED).every(([key, exp]) => {
    const d = results.checks.drawers[key];
    if (!d) return false;
    const kindsOk =
      d.info.thumbnailCount === exp.shots &&
      d.allThumbs.thumbnailCount === exp.shots &&
      d.allThumbs.loaded === exp.shots &&
      d.allThumbs.distinctCaptionCount === exp.shots &&
      d.allThumbs.distinctSrcCount === exp.shots &&
      (d.allThumbs.failures || []).length === 0 &&
      (d.info.brokenImages || []).length === 0;
    const lbOk =
      d.lbOpened &&
      d.lightboxFirst?.hasImg &&
      d.lightboxFirst.imgW > 0 &&
      d.lightboxTraversal?.loaded === exp.shots &&
      (d.lightboxTraversal?.failures || []).length === 0 &&
      /1 \/ /.test(d.lightboxTraversal?.firstBadge || "") &&
      new RegExp(exp.shots + " / " + exp.shots).test(d.lightboxTraversal?.lastBadge || "") &&
      d.lightboxTraversal?.distinctSrcCount === exp.shots &&
      d.lightboxLast?.hasImg &&
      d.lightboxLast.imgW > 0;
    return kindsOk && lbOk;
  });
  const expectedKeys = Object.keys(EXPECTED);
  const apiCatalogOk =
    results.apiCatalog.status === 200 &&
    results.apiCatalog.featureCount >= 77 &&
    Object.entries(EXPECTED).every(([key, exp]) => {
      const f = results.apiCatalog.features[key];
      if (!f || f.shots !== exp.shots) return false;
      const kindCheck = JSON.stringify(f.kinds) === JSON.stringify([...Array(exp.anims).fill("animation"), ...Array(exp.images).fill("image")]);
      return kindCheck && f.captions.every((c) => typeof c === "string" && c.length > 0) && f.related.length > 0;
    }) &&
    results.apiCatalog.topFeatureIds.slice(0, expectedKeys.length).join(",") === expectedKeys.map((k) => EXPECTED[k].id).join(",");
  const animWanted = animationCaptions.length;
  results.ok =
    desktopReady &&
    expectedKeys.every((k, idx) => results.checks.desktop?.indexByKey?.[k] === idx) &&
    (results.checks.desktop?.brokenImages || []).length === 0 &&
    results.checks.desktop?.horizontalOverflow === 0 &&
    drawersOk &&
    animTabClicked &&
    results.checks.animView?.headingText?.includes("その他のモーション") &&
    results.checks.animView?.wantedCount === animWanted &&
    results.checks.animView?.matchedWantedCount === animWanted &&
    results.checks.animView?.loadedMatches === animWanted &&
    (results.checks.animView?.brokenImages || []).length === 0 &&
    results.checks.animView?.horizontalOverflow === 0 &&
    mobileReady &&
    expectedKeys.every((k, idx) => results.checks.mobile?.indexByKey?.[k] === idx) &&
    results.checks.mobile?.gridColumns === 1 &&
    results.checks.mobileCards?.horizontalOverflow === 0 &&
    (results.checks.mobileCards?.brokenImages || []).length === 0 &&
    results.checks.mobile?.horizontalOverflow === 0 &&
    (results.checks.mobile?.brokenImages || []).length === 0 &&
    Object.entries(EXPECTED).every(([key, exp]) => {
      const d = results.checks.mobileDrawers?.[key];
      return !!d && d.ready && d.info?.thumbnailCount === exp.shots && (d.info?.brokenImages || []).length === 0;
    }) &&
    apiCatalogOk &&
    results.consoleErrors.length === 0 &&
    results.pageErrors.length === 0 &&
    results.httpErrors.length === 0 &&
    results.failedRequests.length === 0;
  writeFileSync(join(outDir, "e2e-result.json"), JSON.stringify(results, null, 2));
  console.log(JSON.stringify({
    ok: results.ok,
    api: results.apiCatalog,
    desktop: results.checks.desktop,
    drawers: Object.fromEntries(Object.entries(results.checks.drawers || {}).map(([k, v]) => [k, {
      thumbnails: v.info?.thumbnailCount, thumbsLoaded: v.allThumbs?.loaded, lb: v.lightboxTraversal, firstBadge: v.lightboxFirst?.badge, lastBadge: v.lightboxLast?.badge,
    }])),
    animView: results.checks.animView,
    animTabClicked,
    mobile: { ready: mobileReady, indexByKey: results.checks.mobile?.indexByKey, gridColumns: results.checks.mobile?.gridColumns, overflow: results.checks.mobile?.horizontalOverflow, cardsOverflow: results.checks.mobileCards?.horizontalOverflow, drawerThumbs: Object.fromEntries(Object.entries(results.checks.mobileDrawers || {}).map(([k, v]) => [k, v.info?.thumbnailCount])) },
    consoleErrors: results.consoleErrors,
    pageErrors: results.pageErrors,
    httpErrors: results.httpErrors,
    failedRequests: results.failedRequests,
    ignoredFaviconErrors: results.ignoredFaviconErrors,
  }, null, 2));
  process.exitCode = results.ok ? 0 : 1;
} catch (err) {
  results.error = String(err?.stack || err);
  results.finishedAt = new Date().toISOString();
  writeFileSync(join(outDir, "e2e-result.json"), JSON.stringify(results, null, 2));
  console.log(JSON.stringify(results, null, 2));
  process.exitCode = 2;
} finally {
  try {
    if (targetId) await fetch(`http://127.0.0.1:${debugPort}/json/close/${targetId}`);
  } catch {}
  try {
    if (cdp) cdp.ws.close();
  } catch {}
  try {
    chrome.kill();
  } catch {}
  await sleep(500);
  try {
    rmSync(profileDir, { recursive: true, force: true });
  } catch {}
}
