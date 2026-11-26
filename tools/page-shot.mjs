// Знімок сторінки зали так, як її бачить джерело «Браузер» в OBS: тло сторінки прозоре,
// знімок — PNG із прозорістю. Chrome без вікна, керування через DevTools (без бібліотек).
//
//   node tools/page-shot.mjs <адреса> <файл.png> [скільки чекати, мс]
//
// Друкує рядок JSON: колір тла сторінки й шари кадрів (адреса, ширина, непрозорість).
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const [url, out, waitMs = '4000'] = process.argv.slice(2);
if (!url || !out) {
  console.error('node tools/page-shot.mjs <адреса> <файл.png> [мс]');
  process.exit(2);
}
const chrome = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'slovo-shot-'));
const port = 9333 + Math.floor(Math.random() * 500);
// --disable-extensions: без нього Chrome без вікна на цьому Mac зависає (розширення профілю).
const browser = spawn(chrome, ['--headless=new', '--disable-gpu', '--disable-extensions', '--no-first-run',
  '--user-data-dir=' + profile, '--hide-scrollbars', '--remote-debugging-port=' + port, '--window-size=1280,720', 'about:blank'],
{ stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let ws;
let code = 0;
try {
  let target;
  for (let i = 0; i < 75 && !target; i++) {
    try {
      const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
      target = list.find((t) => t.type === 'page');
    } catch { /* Chrome ще запускається */ }
    if (!target) await sleep(200);
  }
  if (!target) throw new Error('Chrome не запустився');
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((ok, fail) => { ws.onopen = ok; ws.onerror = fail; });
  let id = 0;
  const pending = new Map();
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && pending.has(m.id)) {
      pending.get(m.id)(m);
      pending.delete(m.id);
    }
  };
  const send = (method, params = {}) => new Promise((ok) => {
    const n = ++id;
    pending.set(n, ok);
    ws.send(JSON.stringify({ id: n, method, params }));
  });
  await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 720, deviceScaleFactor: 1, mobile: false });
  // Як в OBS: що сторінка не замалювала — прозоре.
  await send('Emulation.setDefaultBackgroundColorOverride', { color: { r: 0, g: 0, b: 0, a: 0 } });
  await send('Page.navigate', { url });
  await sleep(+waitMs);
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(out, Buffer.from(shot.result.data, 'base64'));
  const info = await send('Runtime.evaluate', {
    returnByValue: true,
    expression: "JSON.stringify({bg: getComputedStyle(document.body).backgroundColor, layers: [...document.images]"
      + ".map(i => ({src: i.src.replace(location.origin, ''), w: i.naturalWidth, opacity: getComputedStyle(i).opacity}))})",
  });
  console.log(info.result.result.value);
} catch (e) {
  console.error(String(e));
  code = 1;
} finally {
  try { if (ws) ws.close(); } catch { /* уже закрито */ }
  browser.kill('SIGKILL');
  await sleep(300);
  fs.rmSync(profile, { recursive: true, force: true });
}
process.exit(code);
