// Essai d'un flux dans le récepteur Google Cast officiel (CAF), dans Chrome sans fenêtre et muet.
//   node castcheck.mjs <adresse du flux .m3u8> [secondes=40] [shaka=0|1] [extra JSON pour MediaInformation]
// Affiche, chaque seconde, la position de lecture, l'image et le SON décodés (octets), puis le journal du récepteur.
// Un flux « bon » : t avance régulièrement, image ET son augmentent.
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { readFileSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const [url, dur = '40', shaka = '0', extra = '{}'] = process.argv.slice(2);
if (!url) { console.error('usage : node castcheck.mjs <url.m3u8> [secondes] [shaka 0|1] [extra JSON]'); process.exit(2); }
const page = readFileSync(join(dirname(fileURLToPath(import.meta.url)), process.env.PAGE || 'cast-recepteur.html'));
const srv = createServer((q, r) => { r.writeHead(200, { 'Content-Type': 'text/html' }); r.end(page); }).listen(0, '127.0.0.1');
await new Promise((ok) => srv.on('listening', ok));
const port = srv.address().port;
const profile = mkdtempSync(join(tmpdir(), 'castcheck-'));
// CDP=<port> : utiliser un navigateur déjà lancé (ex. le simulateur LG webOS 23, Chromium 94) au lieu de Chrome.
const external = process.env.CDP;
const dbg = external ? +external : 9300 + Math.floor(Math.random() * 500);
const chrome = external ? { kill() {} } : spawn('google-chrome', [
  '--headless=new', '--mute-audio', `--user-data-dir=${profile}`, `--remote-debugging-port=${dbg}`,
  '--autoplay-policy=no-user-gesture-required', '--no-first-run', '--disable-gpu',
  // Le framework se croit sur un appareil Cast.
  '--user-agent=Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 CrKey/1.56.500000',
  'about:blank',
], { stdio: 'ignore' });
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
let ws;
for (let i = 0; i < 50 && !ws; i++) {
  await sleep(200);
  try {
    const t = await (await fetch(`http://127.0.0.1:${dbg}/json/list`)).json();
    const p = external ? t.find((x) => x.type === 'page' && !x.url.includes('devtools')) : t.find((x) => x.type === 'page');
    if (p) ws = new WebSocket(p.webSocketDebuggerUrl);
  } catch {}
}
await new Promise((ok) => ws.addEventListener('open', ok));
let id = 0; const wait = new Map();
const logs = [];
ws.addEventListener('message', (m) => {
  const d = JSON.parse(m.data);
  if (d.id && wait.has(d.id)) { wait.get(d.id)(d); wait.delete(d.id); }
  if (d.method === 'Runtime.consoleAPICalled') logs.push('console ' + d.params.args.map((a) => a.value ?? a.description).join(' ').slice(0, 200));
  if (d.method === 'Network.loadingFailed') logs.push('réseau raté ' + d.params.errorText);
  if (d.method === 'Network.requestWillBeSent') { const u = d.params.request.url; if (!u.startsWith('data:')) logs.push('GET ' + u.slice(0, 140)); }
});
const cdp = (method, params = {}) => new Promise((ok) => { const n = ++id; wait.set(n, ok); ws.send(JSON.stringify({ id: n, method, params })); });
const ev = async (expr) => (await cdp('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true })).result?.result?.value;
await cdp('Runtime.enable'); await cdp('Network.enable');
// Le framework récepteur doit se croire sur un appareil Cast (même agent que le lancement de Chrome).
if (external) await cdp('Network.setUserAgentOverride', { userAgent: 'Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/94.0.4606.81 Safari/537.36 CrKey/1.56.500000' });
await cdp('Page.navigate', { url: `http://127.0.0.1:${port}/?shaka=${shaka}&seq=${process.env.SEQ || 0}&diag=${process.env.DIAG || 0}` });
await sleep(4000);
await ev(`charger(${JSON.stringify(url)}, ${extra})`);
for (let s = 1; s <= +dur; s++) {
  await sleep(1000);
  const e = await ev('JSON.stringify(etat())');
  if (s % 2 === 0 || s < 6) console.log(String(s).padStart(3), e);
}
console.log('--- journal du récepteur');
console.log((await ev('journal.join("\\n")')) || '');
console.log('--- requêtes et console (fin)');
const counts = {};
for (const l of logs) { const k = l.replace(/seg\d+\.ts|\d{6,}/g, '#'); counts[k] = (counts[k] || 0) + 1; }
for (const [k, n] of Object.entries(counts).slice(-40)) console.log(n > 1 ? `${n}× ${k}` : k);
ws.close(); chrome.kill(); srv.close(); await sleep(1500); try { rmSync(profile, { recursive: true, force: true }); } catch {}
process.exit(0);
