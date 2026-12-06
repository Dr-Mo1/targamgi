// SPDX-License-Identifier: AGPL-3.0-only
// Layout assertions for the TV page placement modes (cover, above, below, fixed) using scripts/tv-live-page.js.
// Run: node scripts/test-tv-placement.js
'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const { startPage } = require('./tv-live-page');

const root = path.join(__dirname, '..');

function createSseServer() {
  const clients = new Set();
  const urls = [];
  const server = http.createServer((req, res) => {
    if (req.url && req.url.startsWith('/hello')) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ app: 'couchsubs', auth: 1, id: 'test-server', tvs: clients.size }));
      return;
    }
    if (req.url && req.url.startsWith('/pair?validate=1')) {
      // Like SubtitleServer: the page checks its saved key before opening /events.
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ state: 'valid' }));
      return;
    }
    if (req.url && req.url.startsWith('/events')) {
      urls.push(req.url);
      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache',
        Connection: 'keep-alive'
      });
      res.write('retry: 2000\n\n');
      clients.add(res);
      req.on('close', () => clients.delete(res));
      return;
    }
    res.writeHead(404);
    res.end();
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({
        url: 'http://127.0.0.1:' + port,
        urls,
        send(name, data) {
          const payload = 'event: ' + name + '\ndata: ' + JSON.stringify(data) + '\n\n';
          for (const res of clients) res.write(payload);
        },
        close() {
          for (const res of clients) res.end();
          clients.clear();
          return new Promise((done) => server.close(done));
        }
      });
    });
  });
}

function waitFor(check, label, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs;
  return new Promise((resolve, reject) => {
    const tick = () => {
      try {
        if (check()) return resolve();
      } catch (err) {
        return reject(err);
      }
      if (Date.now() >= deadline) return reject(new Error('Timed out waiting for: ' + label));
      setTimeout(tick, 15);
    };
    tick();
  });
}

async function testLg09134() {
  const lgApp = path.join(root, 'journal/codex/lg-0.9.134-release/app.js');
  if (!fs.existsSync(lgApp)) {
    console.log('SKIP lg-0.9.134-release/app.js not present');
    return;
  }
  const srv = await createSseServer();
  const page = startPage({ server: srv.url, key: 'AAAAAAAAAAAAAAAAAAAAAA', port: 2, android8: true, appJs: lgApp });
  try {
    await waitFor(() => srv.urls.length > 0 && page.status() !== '', 'LG page connected');
    assert.ok(srv.urls[0].includes('v=0.9.134'), 'Expected /events?v=0.9.134, got ' + srv.urls[0]);

    const box = { left: 0.30, top: 0.86, right: 0.70, bottom: 0.92 };
    const sub = page.element('subtitle');
    const cover = page.element('subtitle-cover');

    // 1. cover mode with raw box (.30, .86, .70, .92) at 1920x1080
    srv.send('style', { placement: 'cover', background: 90, fontSize: 46, bottomPercent: 7 });
    srv.send('subtitle', { text: 'مرحبا', duration: 8000, box });
    await waitFor(() => page.shown() === 'مرحبا' && cover.className === '', 'cover shown');
    assert.equal(cover.style.left, '553px');
    assert.equal(cover.style.bottom, '73px');
    assert.equal(cover.style.width, '814px');
    assert.equal(cover.style.height, '91px');
    assert.ok(page.diag().includes(' cov on'), 'Expected cov on in diag: ' + page.diag());

    // 2. above mode with raw box (.30, .86, .70, .92): round(0.14 * 1080) + 26 = 177px
    srv.send('style', { placement: 'above', background: 90, fontSize: 46, bottomPercent: 7 });
    await waitFor(() => sub.style.bottom === '177px' && cover.className === 'hidden', 'above layout');
    assert.equal(sub.style.top, 'auto');

    // 3. above mode with PlacementBox pull-in (top 0.876 -> bottom 160px, ~9px gap)
    srv.send('subtitle', { text: 'أعلى مقرب', duration: 8000, box: { left: 0.30, top: 0.876, right: 0.70, bottom: 0.92 } });
    await waitFor(() => page.shown() === 'أعلى مقرب' && sub.style.bottom === '160px', 'above pulled-in layout');

    // 4. below mode with bottom 0.92 > 0.88 flips to above (177px)
    srv.send('style', { placement: 'below', background: 90, fontSize: 46, bottomPercent: 7 });
    srv.send('subtitle', { text: 'أسفل مقلوب', duration: 8000, box });
    await waitFor(() => page.shown() === 'أسفل مقلوب' && sub.style.bottom === '177px', 'below flipped to above');

    // 5. below mode with bottom 0.76 <= 0.88 stays below: round(0.76 * 1080 + 26) = 847px
    srv.send('subtitle', { text: 'أسفل فعلي', duration: 8000, box: { left: 0.30, top: 0.70, right: 0.70, bottom: 0.76 } });
    await waitFor(() => page.shown() === 'أسفل فعلي' && sub.style.top === '847px', 'below actual layout');
    assert.equal(sub.style.bottom, 'auto');

    // 6. fixed mode at bottomPercent 20
    srv.send('style', { placement: 'fixed', background: 90, fontSize: 46, bottomPercent: 20 });
    await waitFor(() => sub.style.bottom === '20%' && cover.className === 'hidden', 'fixed 20% layout');
    assert.equal(sub.style.top, 'auto');

    assert.ok(!page.diag().includes(' err '), 'Unexpected error in diag: ' + page.diag());
    console.log('PASS lg-0.9.134-release placement layout');
  } finally {
    page.close();
    await srv.close();
  }
}

async function testRepoAppJs() {
  const srv = await createSseServer();
  const page = startPage({ server: srv.url, key: 'BBBBBBBBBBBBBBBBBBBBBB', port: 2, android8: true });
  try {
    await waitFor(() => srv.urls.length > 0 && page.status() !== '', 'repo page connected');
    const box = { left: 0.30, top: 0.86, right: 0.70, bottom: 0.92 };
    const sub = page.element('subtitle');
    const cover = page.element('subtitle-cover');

    // cover
    srv.send('style', { placement: 'cover', background: 100, fontSize: 46, bottomPercent: 7 });
    srv.send('subtitle', { text: 'مرحبا', duration: 8000, box });
    await waitFor(() => page.shown() === 'مرحبا' && cover.className === '', 'repo cover shown');
    assert.equal(cover.style.left, '553px');
    assert.equal(cover.style.bottom, '73px');
    assert.equal(cover.style.height, '91px');

    // above on old app.js (gap 0.012 = 13px): round(0.14 * 1080) + 13 = 164px
    srv.send('style', { placement: 'above', background: 90, fontSize: 46, bottomPercent: 7 });
    await waitFor(() => sub.style.bottom === '164px' && cover.className === 'hidden', 'repo above layout');

    // fixed 20%
    srv.send('style', { placement: 'fixed', background: 90, fontSize: 46, bottomPercent: 20 });
    await waitFor(() => sub.style.bottom === '20%' && cover.className === 'hidden', 'repo fixed layout');

    assert.ok(!page.diag().includes(' err '), 'Unexpected error in diag: ' + page.diag());
    console.log('PASS tv-webos/app.js placement layout');
  } finally {
    page.close();
    await srv.close();
  }
}

(async () => {
  await testLg09134();
  await testRepoAppJs();
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
