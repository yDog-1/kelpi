const { createServer } = require('node:http');
const { readFileSync, mkdtempSync, rmSync, writeFileSync } = require('node:fs');
const { tmpdir } = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');

const profile = mkdtempSync(path.join(tmpdir(), 'inbox-firefox-'));
writeFileSync(path.join(profile, 'user.js'), [
  'user_pref("network.proxy.type", 1);',
  'user_pref("network.proxy.http", "127.0.0.1");',
  'user_pref("network.proxy.http_port", 9);',
  'user_pref("network.proxy.ssl", "127.0.0.1");',
  'user_pref("network.proxy.ssl_port", 9);',
  'user_pref("network.proxy.no_proxies_on", "localhost, 127.0.0.1");',
].join('\n'));

const browserCheck = `
window.addEventListener('load', async () => {
  try {
    const panels = () => [...document.querySelectorAll('.panel')];
    const values = () => panels().map(panel => panel.querySelector('textarea').value);
    const expect = (actual, expected, label) => {
      if (JSON.stringify(actual) !== JSON.stringify(expected))
        throw new Error(label + ': expected ' + JSON.stringify(expected) + ', got ' + JSON.stringify(actual));
    };
    const field = panels()[0].querySelector('textarea');
    field.focus();
    // Insert the result of Enter followed by hello, dispatching the same input events.
    for (const text of ['\\n', ...'hello']) {
      field.setRangeText(text, field.selectionStart, field.selectionEnd, 'end');
      field.dispatchEvent(new InputEvent('input', { bubbles: true, data: text }));
    }
    expect(document.activeElement === field, true, 'typing retains focus');
    expect(values(), ['\\nhello', '\\nhello', '\\nhello'], 'synchronized draft');
    panels()[1].querySelector('[data-select="cedar"]').click();
    expect(document.activeElement.dataset.select, 'cedar', 'Cedar focus');
    panels()[1].querySelector('[data-select="atlas"]').click();
    expect(document.activeElement.dataset.select, 'atlas', 'Atlas focus');
    expect(values(), ['\\nhello', '\\nhello', '\\nhello'], 'Atlas round trip textarea.value');
    const restored = panels()[0].querySelector('textarea');
    restored.focus();
    restored.setRangeText('!', restored.value.length, restored.value.length, 'end');
    restored.dispatchEvent(new InputEvent('input', { bubbles: true, data: '!' }));
    expect(values(), ['\\nhello!', '\\nhello!', '\\nhello!'], 'editing restored draft');
    panels()[0].querySelector('[data-select="cedar"]').click();
    panels()[0].querySelector('[data-select="atlas"]').click();
    expect(values(), ['\\nhello!', '\\nhello!', '\\nhello!'], 'edited draft round trip');
    const frame = document.createElement('iframe');
    frame.style.cssText = 'width:320px;height:900px;border:0';
    frame.src = '/viewport';
    document.body.append(frame);
    await new Promise((resolve, reject) => { frame.onload = resolve; frame.onerror = reject; });
    const win = frame.contentWindow;
    const doc = frame.contentDocument;
    expect(win.innerWidth, 320, 'CSS viewport width');
    const strip = doc.querySelector('#preview');
    const bounds = element => { const r = element.getBoundingClientRect(); return [r.left, r.right]; };
    const within = (child, parent, label) => {
      const inner = child.getBoundingClientRect(), outer = parent.getBoundingClientRect();
      if (inner.left < outer.left - 1 || inner.right > outer.right + 1 || inner.top < outer.top - 1 || inner.bottom > outer.bottom + 1)
        throw new Error(label + ': ' + JSON.stringify(inner.toJSON()) + ' outside ' + JSON.stringify(outer.toJSON()));
    };
    const measurements = [];
    for (let index = 0; index < 3; index++) {
      let panel = doc.querySelectorAll('.panel')[index];
      strip.scrollLeft = panel.offsetLeft - strip.offsetLeft - parseFloat(win.getComputedStyle(strip).paddingLeft);
      await new Promise(resolve => win.requestAnimationFrame(resolve));
      const [left, right] = bounds(panel), [stripLeft, stripRight] = bounds(strip);
      const padding = parseFloat(win.getComputedStyle(strip).paddingLeft);
      if (Math.abs(left - stripLeft - padding) > 1 || Math.abs(right - stripRight + padding) > 1)
        throw new Error('panel ' + index + ' does not fill the visible strip: ' + [left, right] + '; strip=' + bounds(strip) + '; columns=' + win.getComputedStyle(strip).gridTemplateColumns + '; client/scroll=' + [strip.clientWidth, strip.scrollWidth]);
      panel.querySelector('[data-select="fjord"]').click();
      panel = doc.querySelectorAll('.panel')[index];
      for (const row of panel.querySelectorAll('.agent, .detail-heading')) {
        for (const badge of row.querySelectorAll('.badge, .stale')) within(badge, row, 'panel ' + index + ' badge');
      }
      const stale = panel.querySelector('[data-select="fjord"]');
      expect(stale.querySelectorAll('.badge, .stale').length, 2, 'stale row badges');
      measurements.push({ panel: index + 1, scrollLeft: strip.scrollLeft, panelBounds: bounds(panel), rowBounds: bounds(stale), badgeBounds: [...stale.querySelectorAll('.badge, .stale')].map(bounds) });
    }
    await fetch('/result', { method: 'POST', body: 'PASS: Atlas textarea.value is "\\\\nhello" in all three layouts; sync and selection focus verified; 320px: ' + JSON.stringify({ innerWidth: win.innerWidth, stripClientWidth: strip.clientWidth, stripScrollWidth: strip.scrollWidth, measurements }) });
  } catch (error) {
    await fetch('/result', { method: 'POST', body: 'FAIL: ' + error.message });
  }
});`;

let browser;
let timer;
const server = createServer((request, response) => {
  if (request.url === '/result' && request.method === 'POST') {
    let result = '';
    request.on('data', chunk => { result += chunk; });
    request.on('end', () => {
      console.log(result);
      process.exitCode = result.startsWith('PASS:') ? 0 : 1;
      response.end('ok');
      cleanup();
    });
    return;
  }
  const files = { '/': 'index.html', '/viewport': 'index.html', '/preview.js': 'preview.js', '/style.css': 'style.css' };
  const file = files[request.url];
  if (!file) { response.writeHead(404).end(); return; }
  let body = readFileSync(path.join(__dirname, file), 'utf8');
  if (request.url === '/') body = body.replace('</body>', `<script>${browserCheck}</script></body>`);
  response.setHeader('Content-Type', file.endsWith('.js') ? 'text/javascript' : file.endsWith('.css') ? 'text/css' : 'text/html');
  response.end(body);
});
function cleanup() {
  clearTimeout(timer);
  server.close();
  if (browser && browser.exitCode === null) browser.kill();
}
server.listen(0, '127.0.0.1', () => {
  browser = spawn(process.env.FIREFOX || 'firefox', ['--headless', '--no-remote', '--profile', profile, `http://127.0.0.1:${server.address().port}/`], { stdio: 'ignore' });
  browser.on('error', error => { console.error(error.message); process.exitCode = 1; cleanup(); });
  browser.on('close', () => {
    rmSync(profile, { recursive: true, force: true });
    if (server.listening) { console.error('Firefox exited before reporting a result'); process.exitCode = 1; cleanup(); }
  });
  timer = setTimeout(() => { console.error('Firefox test timed out'); process.exitCode = 1; cleanup(); }, 30000);
});
