const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const OUT = process.argv[2];
const BASE = process.argv[3] || 'https://knt5.com';
const REPO_MODE = process.argv[4] || 'unknown';
if (!OUT) {
  console.error('usage: node e2e.js <outDir> [baseUrl] [repoMode]');
  process.exit(4);
}

const TV_TITLE = 'Fugu TV';
const TV_FEATURE_ID = 'feat-fugutv-three-size-showcase';

function isFavicon(url) {
  return /favicon\.ico/.test(String(url || ''));
}

(async () => {
  const startedAt = new Date().toISOString();
  const browser = await chromium.launch({
    headless: true,
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox', '--disable-dev-shm-usage']
  });

  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  const consoleErrors = [];
  const pageErrors = [];
  const failedRequests = [];
  const httpErrors = [];
  const ignoredFaviconErrors = [];

  page.on('console', (m) => {
    if (m.type() === 'error') {
      const loc = m.location()?.url || '';
      const txt = `${m.text()} @${loc}`;
      if (isFavicon(loc)) ignoredFaviconErrors.push(txt);
      else consoleErrors.push(txt);
    }
  });
  page.on('pageerror', (e) => pageErrors.push(String(e)));
  page.on('requestfailed', (r) => {
    if (isFavicon(r.url())) ignoredFaviconErrors.push(r.url() + ' ' + (r.failure()?.errorText || ''));
    else failedRequests.push(r.url() + ' ' + (r.failure()?.errorText || ''));
  });
  page.on('response', (r) => {
    if (r.status() >= 400) {
      if (isFavicon(r.url())) ignoredFaviconErrors.push(r.url() + ' ' + r.status());
      else httpErrors.push(r.url() + ' ' + r.status());
    }
  });

  await page.goto(BASE + '/progress/', { waitUntil: 'domcontentloaded', timeout: 60000 });
  await page.waitForSelector('.feature-card', { timeout: 30000 });
  await page.waitForFunction((t) => {
    const cards = [...document.querySelectorAll('.feature-card')];
    return cards.some((c) => c.innerText.includes(t));
  }, TV_TITLE, { timeout: 30000 });
  const tvCard = page.locator('.feature-card').filter({ hasText: TV_TITLE }).first();
  await tvCard.scrollIntoViewIfNeeded();
  await page.waitForFunction((t) => {
    const c = [...document.querySelectorAll('.feature-card')].find((x) => x.innerText.includes(t));
    const im = c ? c.querySelector('img') : null;
    return !!(im && im.complete && im.naturalWidth > 0);
  }, TV_TITLE, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(800);

  const desktop = await page.evaluate(() => {
    const c = [...document.querySelectorAll('.feature-card')].find((x) => (x.innerText || '').includes('Fugu TV'));
    const imgs = c ? [...c.querySelectorAll('img')].map((i) => ({
      src: i.src, w: i.naturalWidth, h: i.naturalHeight, complete: i.complete
    })) : [];
    const badge = c ? c.querySelector('.feature-thumb-badge') : null;
    const wrap = c ? c.querySelector('.feature-thumb-wrap') : null;
    const allCards = [...document.querySelectorAll('.feature-card')];
    return {
      title: document.title,
      cardCount: allCards.length,
      tvCardIndex: c ? allCards.indexOf(c) : -1,
      firstCardTitle: c ? (c.querySelector('h3')?.textContent || '') : '',
      firstCardText: c ? (c.innerText || '').slice(0, 700) : '',
      firstCardImgs: imgs,
      overflowPx: Math.max(0, document.documentElement.scrollWidth - window.innerWidth),
      badge: badge?.textContent || '',
      wrapClass: wrap?.className || ''
    };
  });
  await page.screenshot({ path: path.join(OUT, 'kantalab-desktop-home.png'), fullPage: false });

  await tvCard.locator('.feature-card-foot .btn-text').first().click();
  await page.waitForSelector('#detailDrawer:not([hidden])', { timeout: 10000 });
  await page.waitForTimeout(900);

  const readDrawer = async () => page.evaluate(() => {
    const d = document.getElementById('detailDrawer');
    const txt = d.innerText || '';
    const stageImg = d.querySelector('.drawer-gallery-media img');
    const thumbs = [...d.querySelectorAll('.drawer-gallery-thumb')];
    const imgs = [...d.querySelectorAll('img')].map((i) => ({
      src: i.src, w: i.naturalWidth, h: i.naturalHeight, complete: i.complete
    }));
    return {
      title: d.querySelector('#drawerTitle')?.textContent || '',
      hasTvText: txt.includes('Fugu TV'),
      hasRickroll: txt.includes('リックロール'),
      hasHonestNote: txt.includes('製品の動画再生機能ではありません'),
      hasSizes: txt.includes('1x1 SMALL') && txt.includes('3x2 WIDE') && txt.includes('4x3 THEATER WALL'),
      hasPrices: txt.includes('5,000C') && txt.includes('15,000C') && txt.includes('30,000C'),
      hasSpecs: txt.includes('正直な注記'),
      galleryClass: d.querySelector('.drawer-gallery')?.className || '',
      thumbCount: thumbs.length,
      imgCount: imgs.length,
      brokenImgs: imgs.filter((i) => i.complete === false || i.w === 0).length,
      stageImg: stageImg ? { src: stageImg.src, w: stageImg.naturalWidth, h: stageImg.naturalHeight, complete: stageImg.complete } : null
    };
  });

  const drawer = await readDrawer();
  await page.screenshot({ path: path.join(OUT, 'kantalab-desktop-drawer.png'), fullPage: false });

  // Select the 5th thumbnail (first animation: showroom webp) and verify it renders in the stage.
  let drawerAnimation = null;
  if (drawer.thumbCount >= 5) {
    await page.locator('#detailDrawer .drawer-gallery-thumb').nth(4).click({ timeout: 5000 });
    await page.waitForTimeout(700);
    drawerAnimation = await page.evaluate(() => {
      const d = document.getElementById('detailDrawer');
      const img = d.querySelector('.drawer-gallery-media img');
      return {
        caption: d.querySelector('.drawer-gallery-caption')?.textContent || '',
        imgSrc: img?.src || '',
        imgW: img?.naturalWidth || 0,
        imgH: img?.naturalHeight || 0,
        complete: Boolean(img?.complete)
      };
    });
    await page.screenshot({ path: path.join(OUT, 'kantalab-desktop-drawer-animation.png'), fullPage: false });
  }

  // Open lightbox from the stage, then navigate to the animation slide.
  await page.locator('#detailDrawer .drawer-gallery-stage').click({ timeout: 5000 });
  await page.waitForSelector('#mediaLightbox:not([hidden])', { timeout: 8000 });
  await page.waitForTimeout(700);

  const readLightbox = async () => page.evaluate(() => {
    const l = document.getElementById('mediaLightbox');
    const img = l.querySelector('.lightbox-img') || l.querySelector('img');
    return {
      hidden: l.hidden,
      text: (l.innerText || '').slice(0, 260),
      src: img?.src || '',
      complete: Boolean(img?.complete),
      w: img?.naturalWidth || 0,
      h: img?.naturalHeight || 0,
      caption: document.getElementById('lightboxCaption')?.textContent || '',
      navButtons: l.querySelectorAll('.lightbox-nav button').length
    };
  });

  const lbShots = [];
  lbShots.push(await readLightbox());
  await page.screenshot({ path: path.join(OUT, 'kantalab-desktop-lightbox-1.png'), fullPage: false });

  // Lightbox opened from the selected 5th thumbnail: slide 5/13 is the showroom animation.
  // Step once to slide 6/13 (theater animation) and verify navigation.
  const navCount = await page.locator('#lightboxPanel .lightbox-nav button').count();
  if (navCount > 1) {
    await page.locator('#lightboxPanel .lightbox-nav button').nth(1).click({ timeout: 5000 });
    await page.waitForTimeout(500);
    lbShots.push(await readLightbox());
    await page.screenshot({ path: path.join(OUT, 'kantalab-desktop-lightbox-animation.png'), fullPage: false });
  }

  await page.locator('.lightbox-close-btn').click({ timeout: 5000 }).catch(() => {});
  await page.waitForTimeout(300);
  await page.locator('#detailDrawer .drawer-head button').first().click({ timeout: 5000 }).catch(() => {});
  await page.waitForTimeout(400);

  const apiCheck = await page.evaluate(async (targetId) => {
    const res = await fetch('/api/lab/catalog');
    const j = await res.json();
    const featureIndex = j.features.findIndex((x) => x.id === targetId);
    const f = featureIndex >= 0 ? j.features[featureIndex] : null;
    if (!f) return { missing: true, featureCount: j.features.length, topIds: j.features.slice(0, 6).map((x) => x.id) };
    return {
      firstId: f.id,
      featureIndex,
      featureCount: j.features.length,
      topIds: j.features.slice(0, 6).map((x) => x.id),
      firstPlay: f.play,
      firstStage: f.stage,
      date: f.implemented_date,
      relatedCommands: f.related_commands,
      shotCount: f.screenshots.length,
      kinds: f.screenshots.map((s) => s.kind),
      captions: f.screenshots.map((s) => s.caption),
      urls: f.screenshots.map((s) => s.url),
      tvRates: j.rates.filter((r) => r.id.startsWith('rate-fugutv')).map((r) => ({
        id: r.id, name: r.name, value: r.value, note: r.note
      })),
      tvCommand: (() => {
        const c = j.commands.find((x) => x.cmd === '/tv');
        return c ? { cmd: c.cmd, desc: c.desc, usage: c.usage } : null;
      })()
    };
  }, TV_FEATURE_ID);

  // Animations view: confirm all 4 TV animations appear in the other media section.
  // Fulfill media requests locally during this check to avoid loading 165 lazy images over the public tunnel.
  const tinyPng = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=',
    'base64'
  );
  await page.route('**/api/lab/media/**', async (route) => {
    await route.fulfill({ status: 200, contentType: 'image/png', body: tinyPng });
  });
  await page.locator('.view-tab', { hasText: 'アニメーション一覧' }).click({ timeout: 8000 });
  await page.waitForSelector('.anim-media-section .anim-media-card', { timeout: 15000 });
  await page.waitForFunction(() => {
    const sec = document.querySelector('.anim-media-section');
    if (!sec) return false;
    const imgs = [...sec.querySelectorAll('img')];
    return imgs.length > 0 && imgs.every((i) => i.complete && i.naturalWidth > 0);
  }, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(600);
  const animSection = await page.evaluate(() => {
    const section = document.querySelector('.anim-media-section');
    const cards = [...document.querySelectorAll('.anim-media-card')];
    const titles = cards.map((c) => c.querySelector('.anim-media-title')?.textContent || '');
    const tvTitles = titles.filter((t) => /実機アニメーション/.test(t) && /(ショールーム全景|THEATER WALL接写|3x2 WIDE接写|1x1 SMALL接写)/.test(t));
    const imgs = [...(section ? section.querySelectorAll('img') : [])].map((i) => ({
      src: i.src, w: i.naturalWidth, h: i.naturalHeight, complete: i.complete
    }));
    return {
      heading: section?.querySelector('h2')?.textContent || '',
      cardCount: cards.length,
      tvTitles,
      imgCount: imgs.length,
      brokenImgs: imgs.filter((i) => i.complete === false || i.w === 0).length
    };
  });
  await page.unroute('**/api/lab/media/**');
  await page.waitForTimeout(300);

  // Rates view filtered to "Fugu TV".
  await page.locator('.view-tab').nth(2).click();
  await page.waitForSelector('#rateFilterInput', { timeout: 10000 });
  await page.locator('#rateFilterInput').fill('Fugu TV');
  await page.waitForTimeout(800);
  const ratesDesktop = await page.evaluate(() => {
    const rows = [...document.querySelectorAll('.catalog-row')];
    return {
      rowCount: rows.length,
      names: rows.map((r) => r.querySelector('.rate-name')?.textContent || ''),
      values: rows.map((r) => r.querySelector('.rate-value')?.textContent || '')
    };
  });
  await page.screenshot({ path: path.join(OUT, 'kantalab-desktop-rates.png'), fullPage: false });

  // Mobile viewport.
  const mctx = await browser.newContext({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2
  });
  const mp = await mctx.newPage();
  const mConsole = [];
  const mPage = [];
  const mFailed = [];
  const mHttp = [];
  const mIgnored = [];
  mp.on('console', (m) => {
    if (m.type() === 'error') {
      const loc = m.location()?.url || '';
      if (isFavicon(loc)) mIgnored.push(`${m.text()} @${loc}`);
      else mConsole.push(`${m.text()} @${loc}`);
    }
  });
  mp.on('pageerror', (e) => mPage.push(String(e)));
  mp.on('requestfailed', (r) => {
    if (isFavicon(r.url())) mIgnored.push(r.url());
    else mFailed.push(r.url() + ' ' + (r.failure()?.errorText || ''));
  });
  mp.on('response', (r) => {
    if (r.status() >= 400) {
      if (isFavicon(r.url())) mIgnored.push(r.url() + ' ' + r.status());
      else mHttp.push(r.url() + ' ' + r.status());
    }
  });

  await mp.goto(BASE + '/progress/', { waitUntil: 'domcontentloaded', timeout: 60000 });
  await mp.waitForSelector('.feature-card', { timeout: 30000 });
  await mp.waitForFunction((t) => {
    const cards = [...document.querySelectorAll('.feature-card')];
    return cards.some((c) => c.innerText.includes(t));
  }, TV_TITLE, { timeout: 30000 });
  const mtvCard = mp.locator('.feature-card').filter({ hasText: TV_TITLE }).first();
  await mtvCard.scrollIntoViewIfNeeded();
  await mp.waitForTimeout(1000);

  const mobile = await mp.evaluate(() => {
    const c = [...document.querySelectorAll('.feature-card')].find((x) => (x.innerText || '').includes('Fugu TV'));
    const imgs = c ? [...c.querySelectorAll('img')].map((i) => ({
      src: i.src, complete: i.complete, w: i.naturalWidth, h: i.naturalHeight
    })) : [];
    const wrap = c ? c.querySelector('.feature-thumb-wrap') : null;
    const badge = c ? c.querySelector('.feature-thumb-badge') : null;
    return {
      firstCardTitle: c ? (c.querySelector('h3')?.textContent || '') : '',
      badge: badge?.textContent || '',
      overflowPx: Math.max(0, document.documentElement.scrollWidth - window.innerWidth),
      imgs,
      brokenImgs: imgs.filter((i) => !i.complete || i.w === 0).length,
      wrapClass: wrap?.className || ''
    };
  });
  await mp.screenshot({ path: path.join(OUT, 'kantalab-mobile-home.png'), fullPage: false });

  await mtvCard.locator('.feature-card-foot .btn-text').first().click({ timeout: 5000 }).catch(() => {});
  await mp.waitForSelector('#detailDrawer:not([hidden])', { timeout: 8000 }).catch(() => {});
  await mp.waitForTimeout(800);
  let mAnimation = null;
  const mThumbCount = await mp.locator('#detailDrawer .drawer-gallery-thumb').count();
  if (mThumbCount >= 5) {
    await mp.locator('#detailDrawer .drawer-gallery-thumb').nth(4).click({ timeout: 5000 }).catch(() => {});
    await mp.waitForTimeout(600);
    mAnimation = await mp.evaluate(() => {
      const d = document.getElementById('detailDrawer');
      const img = d.querySelector('.drawer-gallery-media img');
      return {
        caption: d.querySelector('.drawer-gallery-caption')?.textContent || '',
        imgW: img?.naturalWidth || 0,
        imgH: img?.naturalHeight || 0,
        complete: Boolean(img?.complete)
      };
    });
  }
  const mdrawer = await mp.evaluate(() => {
    const d = document.getElementById('detailDrawer');
    const imgs = [...d.querySelectorAll('img')].map((i) => ({
      src: i.src, complete: i.complete, w: i.naturalWidth
    }));
    return {
      hidden: d.hidden,
      title: d.querySelector('#drawerTitle')?.textContent || '',
      hasTvText: (d.innerText || '').includes('Fugu TV'),
      hasHonestNote: (d.innerText || '').includes('製品の動画再生機能ではありません'),
      thumbCount: d.querySelectorAll('.drawer-gallery-thumb').length,
      imgCount: imgs.length,
      brokenImgs: imgs.filter((i) => !i.complete || i.w === 0).length,
      overflowPx: Math.max(0, document.documentElement.scrollWidth - window.innerWidth)
    };
  });
  await mp.screenshot({ path: path.join(OUT, 'kantalab-mobile-drawer.png'), fullPage: false });

  await browser.close();

  const kinds = apiCheck.kinds || [];
  const expectedKinds = ['image', 'image', 'image', 'image', 'animation', 'animation', 'animation', 'animation', 'image', 'image', 'image', 'image', 'image', 'image', 'image', 'animation'];
  const apiOk = Boolean(apiCheck.kinds)
    && apiCheck.firstId === TV_FEATURE_ID
    && apiCheck.shotCount === 16
    && JSON.stringify(kinds) === JSON.stringify(expectedKinds)
    && Array.isArray(apiCheck.captions) && apiCheck.captions.length === 16
    && apiCheck.captions[11].includes('URL')
    && apiCheck.captions[12].includes('tv: accepted')
    && apiCheck.captions[13].includes('操作画面')
    && apiCheck.captions[14].includes('実再生')
    && apiCheck.captions[15].includes('連続アニメーション')
    && apiCheck.tvRates.length === 2
    && apiCheck.tvRates.some((r) => r.id === 'rate-fugutv-three-sizes' && r.value.includes('5,000C') && r.value.includes('15,000C') && r.value.includes('30,000C'))
    && apiCheck.tvRates.some((r) => r.id === 'rate-fugutv-showcase' && r.value.includes('全16メディア') && r.note.includes('実再生映像'))
    && apiCheck.tvCommand && !/verify|admin/.test(apiCheck.tvCommand.usage || '');
  const animSectionOk = animSection.tvTitles.length === 4 && animSection.brokenImgs === 0;
  const desktopOk = desktop.firstCardTitle.includes('Fugu TV')
    && desktop.overflowPx === 0
    && desktop.firstCardImgs.length > 0
    && desktop.firstCardImgs.every((i) => i.complete && i.w > 0)
    && desktop.badge.includes('全16件');
  const drawerOk = drawer.title.includes('Fugu TV')
    && drawer.hasRickroll
    && drawer.hasHonestNote
    && drawer.hasSizes
    && drawer.hasPrices
    && drawer.hasSpecs
    && drawer.thumbCount === 16
    && drawer.brokenImgs === 0
    && drawer.stageImg && drawer.stageImg.complete && drawer.stageImg.w > 0;
  const drawerAnimOk = Boolean(drawerAnimation && drawerAnimation.complete && drawerAnimation.imgW > 0 && drawerAnimation.caption.includes('実機アニメーション'));
  const lightboxOk = lbShots.length >= 2
    && lbShots[0].complete && lbShots[0].w > 0
    && /5\s*\/\s*16/.test(lbShots[0].text || '')
    && lbShots[0].caption.includes('実機アニメーション')
    && lbShots[1].complete && lbShots[1].w > 0
    && /6\s*\/\s*16/.test(lbShots[1].text || '')
    && lbShots[1].caption.includes('4x3 THEATER WALL接写の実機アニメーション');
  const ratesOk = ratesDesktop.rowCount >= 2
    && ratesDesktop.names.some((n) => n.includes('Fugu TV 3サイズ'))
    && ratesDesktop.names.some((n) => n.includes('ショーケース'));
  const mobileOk = mobile.firstCardTitle.includes('Fugu TV')
    && mobile.overflowPx === 0
    && mobile.brokenImgs === 0
    && mobile.badge.includes('全16件');
  const mdrawerOk = mdrawer.title.includes('Fugu TV')
    && mdrawer.hasTvText
    && mdrawer.hasHonestNote
    && mdrawer.thumbCount === 16
    && mdrawer.brokenImgs === 0
    && mdrawer.overflowPx === 0
    && Boolean(mAnimation && mAnimation.complete && mAnimation.imgW > 0 && mAnimation.caption.includes('実機アニメーション'));
  const errorsOk = consoleErrors.length === 0 && pageErrors.length === 0 && failedRequests.length === 0 && httpErrors.length === 0
    && mConsole.length === 0 && mPage.length === 0 && mFailed.length === 0 && mHttp.length === 0;

  const ok = apiOk && animSectionOk && desktopOk && drawerOk && drawerAnimOk && lightboxOk && ratesOk && mobileOk && mdrawerOk && errorsOk;
  const result = {
    baseUrl: BASE,
    startedAt,
    repoMode: REPO_MODE,
    ok,
    consoleErrors,
    pageErrors,
    failedRequests,
    httpErrors,
    ignoredFaviconErrors,
    mobileConsoleErrors: mConsole,
    mobilePageErrors: mPage,
    mobileFailedRequests: mFailed,
    mobileHttpErrors: mHttp,
    mobileIgnoredFaviconErrors: mIgnored,
    checks: {
      subChecks: { apiOk, animSectionOk, desktopOk, drawerOk, drawerAnimOk, lightboxOk, ratesOk, mobileOk, mdrawerOk, errorsOk },
      desktop,
      desktopDrawer: drawer,
      desktopDrawerAnimation: drawerAnimation,
      lightbox: lbShots,
      animSection,
      ratesDesktop,
      api: apiCheck,
      mobile,
      mobileDrawer: mdrawer,
      mobileAnimation: mAnimation
    }
  };
  fs.writeFileSync(path.join(OUT, 'e2e-result.json'), JSON.stringify(result, null, 2), 'utf8');
  const summary = {
    ok,
    baseUrl: BASE,
    repoMode: REPO_MODE,
    subChecks: result.checks.subChecks,
    firstCardTitle: desktop.firstCardTitle,
    cardCount: desktop.cardCount,
    badge: desktop.badge,
    desktopFirstImg: desktop.firstCardImgs[0] || null,
    desktopOverflow: desktop.overflowPx,
    animSection,
    drawer: {
      title: drawer.title, thumbCount: drawer.thumbCount, brokenImgs: drawer.brokenImgs,
      hasHonestNote: drawer.hasHonestNote, hasPrices: drawer.hasPrices
    },
    drawerAnimation,
    lightbox: lbShots.map((s) => ({ complete: s.complete, w: s.w, h: s.h, caption: s.caption, text: s.text })),
    ratesDesktop,
    api: {
      firstId: apiCheck.firstId, featureIndex: apiCheck.featureIndex, featureCount: apiCheck.featureCount,
      topIds: apiCheck.topIds, shotCount: apiCheck.shotCount, kinds: apiCheck.kinds,
      tvRateIds: apiCheck.tvRates.map((r) => r.id), tvCommand: apiCheck.tvCommand
    },
    mobile: {
      title: mobile.firstCardTitle, overflowPx: mobile.overflowPx, brokenImgs: mobile.brokenImgs, badge: mobile.badge
    },
    mobileDrawer: mdrawer,
    mobileAnimation: mAnimation,
    errors: {
      consoleErrors: consoleErrors.length, pageErrors: pageErrors.length,
      failedRequests: failedRequests.length, httpErrors: httpErrors.length,
      ignoredFaviconErrors: ignoredFaviconErrors.length,
      mConsole: mConsole.length, mPage: mPage.length, mFailed: mFailed.length, mHttp: mHttp.length
    }
  };
  fs.writeFileSync(path.join(OUT, 'e2e-console.log'), JSON.stringify(summary, null, 2), 'utf8');
  console.log(JSON.stringify(summary, null, 2));
  process.exit(ok ? 0 : 2);
})().catch((e) => {
  console.error('FATAL', e);
  process.exit(3);
});
