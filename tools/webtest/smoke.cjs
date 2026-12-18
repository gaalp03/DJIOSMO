// Browser smoke test against the dev server (stand-in backend, no camera):
//   gradle -Plumaia.jvmOnly=true :remote:devServer      (prints PIN and OBS URL)
//   node tools/webtest/smoke.cjs http://127.0.0.1:8099 <PIN> "<OBS URL>" [screenshotDir]
// Pairs with the PIN, opens every page in iPhone/iPad/desktop viewports and fails on JS errors.
const { chromium, devices } = require('playwright');

const [base, pin, obsUrl, shots] = process.argv.slice(2);
if (!base || !pin || !obsUrl) { console.error('usage: smoke.cjs BASE PIN OBS_URL [shotDir]'); process.exit(2); }

const errors = [];
function watch(page, label) {
  page.on('pageerror', e => errors.push(`${label}: pageerror ${e.message}`));
  page.on('console', m => { if (m.type() === 'error' && !/Failed to load resource.*(403|401)/.test(m.text())) errors.push(`${label}: console ${m.text()}`); });
}
async function shot(page, name) { if (shots) await page.screenshot({ path: `${shots}/${name}.png` }); }
function check(cond, msg) { if (!cond) errors.push('assert: ' + msg); }

(async () => {
  const browser = await chromium.launch();
  // --- iPhone (landscape) -------------------------------------------------------------
  const iphone = await browser.newContext({ ...devices['iPhone 13 landscape'] });
  const p = await iphone.newPage(); watch(p, 'iphone');
  await p.goto(base + '/');
  for (const d of pin) await p.locator('#keypad button', { hasText: new RegExp('^' + d + '$') }).first().click();
  await p.waitForURL(/\/control/, { timeout: 10000 });
  await p.waitForFunction(() => document.querySelector('#connDot')?.classList.contains('ok'), null, { timeout: 10000 }).catch(() => errors.push('iphone: did not become the controller'));
  await p.waitForTimeout(800);
  check(await p.locator('#joyZone').isVisible(), 'joystick visible on iPhone');
  check(await p.locator('#recBtn').isVisible(), 'record button visible on iPhone');
  await shot(p, 'iphone-control');
  // Settings sheet opens and every tab renders.
  const settings = p.locator('#btnSettings');
  if (await settings.count()) {
    await settings.click();
    const n = await p.locator('#tabs .tab').count(); check(n >= 6, 'settings has tabs (' + n + ')');
    for (let i = 0; i < n; i++) { await p.locator('#tabs .tab').nth(i).click(); await p.waitForTimeout(120); }
    await shot(p, 'iphone-settings');
  } else errors.push('iphone: settings button not found');
  const token = await p.evaluate(() => localStorage.getItem('lumaia.token'));
  check(!!token, 'token stored after pairing');

  // --- iPad (dashboard) ----------------------------------------------------------------
  const ipad = await browser.newContext({ ...devices['iPad Pro 11 landscape'] });
  await ipad.addInitScript(t => localStorage.setItem('lumaia.token', t), token);
  const q = await ipad.newPage(); watch(q, 'ipad');
  await q.goto(base + '/control'); await q.waitForTimeout(1500);
  check(await q.evaluate(() => document.body.classList.contains('dash')), 'iPad uses dashboard layout');
  await shot(q, 'ipad-control');

  // --- Layout: essential controls must stay inside the viewport on small and large phones ---
  for (const [name, dev] of [['iPhone SE landscape', devices['iPhone SE landscape']], ['iPhone 15 Pro Max landscape', devices['iPhone 15 Pro Max landscape']], ['iPhone 13 portrait', devices['iPhone 13']]]) {
    const c = await browser.newContext({ ...dev });
    await c.addInitScript(t => localStorage.setItem('lumaia.token', t), token);
    const pg = await c.newPage(); watch(pg, name);
    await pg.goto(base + '/control'); await pg.waitForTimeout(1200);
    const off = await pg.evaluate(() => {
      const W = innerWidth, H = innerHeight, bad = [];
      for (const id of ['recBtn', 'estopBtn', 'joyZone', 'btnSettings']) {
        const e = document.getElementById(id); if (!e) { bad.push(id + ' missing'); continue; }
        const b = e.getBoundingClientRect();
        if (getComputedStyle(e).display === 'none' || b.width === 0) { bad.push(id + ' hidden'); continue; }
        if (b.left < -0.5 || b.top < -0.5 || b.right > W + 0.5 || b.bottom > H + 0.5) bad.push(id + ' off-screen');
      }
      return bad;
    });
    check(off.length === 0, name + ': ' + off.join(', '));
    await shot(pg, 'layout-' + name.replace(/\s+/g, '-'));
    await c.close();
  }

  // --- Laptop: monitor, network test, clock ---------------------------------------------
  const lap = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  await lap.addInitScript(t => localStorage.setItem('lumaia.token', t), token);
  for (const path of ['/monitor', '/tools/network', '/tools/clock']) {
    const r = await lap.newPage(); watch(r, path);
    const resp = await r.goto(base + path); check(resp.ok(), path + ' HTTP ' + resp.status());
    await r.waitForTimeout(1200); await shot(r, 'laptop' + path.replace(/\//g, '-'));
    await r.close();
  }
  // --- OBS browser source (no token, key only) -------------------------------------------
  const obs = await browser.newContext({ viewport: { width: 1920, height: 1080 } });
  const o = await obs.newPage(); watch(o, 'obs');
  const resp = await o.goto(obsUrl + '&diag=1'); check(resp.ok(), 'obs HTTP ' + resp.status());
  await o.waitForTimeout(1500);
  const diag = await o.locator('#diag').textContent();
  check(/WS ok/.test(diag || ''), 'OBS page connected over WebSocket (diag: ' + diag + ')');
  await shot(o, 'obs');
  const bad = await o.goto(base + '/obs?k=wrong'); check(bad.status() === 403, 'OBS wrong key → 403');
  // Unauthenticated API access must be refused.
  const anon = await browser.newContext(); const a = await anon.newPage();
  const s = await a.goto(base + '/api/session'); check(s.status() === 401, '/api/session without token → 401 (got ' + s.status() + ')');

  await browser.close();
  if (errors.length) { console.error('SMOKE FAIL\n' + errors.join('\n')); process.exit(1); }
  console.log('SMOKE OK');
})().catch(e => { console.error(e); process.exit(1); });
