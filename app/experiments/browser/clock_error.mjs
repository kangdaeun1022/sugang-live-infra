// 화면 시계 보정 방식 비교: (A) 페이지에 박힌 서버 시각을 한 번만 쓰는 방식 vs (B) /api/time 5회 중 왕복 최소값.
// 기준값 G: 지연 없이 /api/time 40회 중 왕복 최소 표본의 오프셋. 오차 = |추정 오프셋 - G|.
import { spawn } from 'node:child_process';
const BASE = 'http://localhost:8080';
const latencies = (process.argv[2] || '0,50,150,300').split(',').map(Number);
const reps = Number(process.argv[3] || '10');
const chrome = spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ['--headless=new', '--remote-debugging-port=9335', '--user-data-dir=/tmp/claude-502/clock-profile', 'about:blank'], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
for (let i = 0; i < 50; i++) { try { await fetch('http://127.0.0.1:9335/json/version'); break; } catch { await sleep(200); } }
const pages = await (await fetch('http://127.0.0.1:9335/json/list')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((r) => (ws.onopen = r));
let id = 0; const pending = new Map();
ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
const evaluate = async (expression) => { const m = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (m.result.exceptionDetails) throw new Error(JSON.stringify(m.result.exceptionDetails)); return m.result.result.value; };
await send('Network.enable'); await send('Page.enable');
await send('Page.navigate', { url: BASE + '/' }); await sleep(800);

const attemptPath = await evaluate(`(async () => {
  const form = (o) => Object.entries(o).flatMap(([k, v]) => [].concat(v).map((x) => encodeURIComponent(k) + '=' + encodeURIComponent(x))).join('&');
  const post = (url, body) => fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: form(body) });
  await post('/nickname', { nickname: 'clock' });
  const set = await post('/sets', { title: '시계 측정', skin: 'DKU', code: ['C1'], name: ['가'], credit: ['3'], schedule: ['월1'] });
  const attempt = await post(new URL(set.url).pathname + '/attempts', {});
  return new URL(attempt.url).pathname;
})()`);

const truth = await evaluate(`(async () => { let best = null;
  for (let i = 0; i < 40; i++) { const t0 = Date.now(); const { now } = await (await fetch('/api/time', { cache: 'no-store' })).json(); const t1 = Date.now();
    const rtt = t1 - t0; if (!best || rtt < best.rtt) best = { rtt, offset: now + rtt / 2 - t1 }; }
  return best; })()`);
console.log(`기준 G = ${truth.offset.toFixed(1)}ms (왕복 ${truth.rtt}ms)`);

const median = (a) => { const s = [...a].sort((x, y) => x - y); return s[Math.floor(s.length / 2)]; };
for (const latency of latencies) {
  await send('Network.emulateNetworkConditions', { offline: false, latency, downloadThroughput: -1, uploadThroughput: -1 });
  const errA = [], errB = [];
  for (let k = 0; k < reps; k++) {
    await send('Page.navigate', { url: BASE + attemptPath });
    for (let w = 0; w < 100; w++) { await sleep(100); try { if (await evaluate('ServerClock.syncedOffset !== null')) break; } catch (e) {} }
    const r = await evaluate('({ a: ServerClock.initialOffset, b: ServerClock.syncedOffset })');
    errA.push(Math.abs(r.a - truth.offset)); errB.push(Math.abs(r.b - truth.offset));
  }
  console.log(`지연 ${latency}ms: A(한 번) 오차 중앙값 ${median(errA).toFixed(0)}ms 최대 ${Math.max(...errA).toFixed(0)}ms | B(5회 최소 왕복) 중앙값 ${median(errB).toFixed(1)}ms 최대 ${Math.max(...errB).toFixed(1)}ms`);
}
ws.close(); chrome.kill();
