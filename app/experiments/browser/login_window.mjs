// 로그인 시간창: 화면이 "열림"을 보여주는 순간(처음)과 "마감 직전"(남은 0.15초 이하)에 누르면 서버는 어떻게 판단하나.
// 옛 방식(페이지 값 한 번) vs 새 방식(5회 최소 왕복 + 도착 시각 기준 표시)을 지연별로 비교한다.
// 사용: node login_window.mjs <지연ms,...> <반복수>
import { spawn } from 'node:child_process';
const latencies = (process.argv[2] || '0,150,300').split(',').map(Number);
const reps = Number(process.argv[3] || '5');
const BASE = 'http://localhost:8080';
const chrome = spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ['--headless=new', '--remote-debugging-port=9336', '--user-data-dir=/tmp/claude-502/login-window-profile', 'about:blank'], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
for (let i = 0; i < 50; i++) { try { await fetch('http://127.0.0.1:9336/json/version'); break; } catch { await sleep(200); } }
const pages = await (await fetch('http://127.0.0.1:9336/json/list')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((r) => (ws.onopen = r));
let id = 0; const pending = new Map();
ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
const evaluate = async (expression) => { const m = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (m.result.exceptionDetails) throw new Error(JSON.stringify(m.result.exceptionDetails)); return m.result.result.value; };
await send('Network.enable'); await send('Page.enable');

const oneCycle = `(async () => {
  const W = window.LoginWindow;
  const wait = async (cond) => { while (!cond(W.displayedPos())) await new Promise((r) => setTimeout(r, 1)); };
  const press = async () => (await (await fetch('/api/login-window/try', { method: 'POST' })).json()).cyclePosMs;
  await wait((p) => p > W.open + 500);            // 닫힌 구간에서 시작
  await wait((p) => W.displayedOpen(p));          // 화면에 열림이 뜨자마자
  const first = await press();
  await wait((p) => W.displayedOpen(p) && W.open - W.guard - p <= 150); // 화면상 마감 직전
  const last = await press();
  return { first, last };
})()`;

for (const latency of latencies) {
  await send('Network.emulateNetworkConditions', { offline: false, latency, downloadThroughput: -1, uploadThroughput: -1 });
  for (const mode of ['old', 'new']) {
    const rows = [];
    for (let k = 0; k < reps; k++) {
      await send('Page.navigate', { url: `${BASE}/login-window?mode=${mode}` });
      await sleep(2500 + latency * 12);
      rows.push(await evaluate(oneCycle));
    }
    const open = 5000, cycle = 15000;
    const firstEarly = rows.filter((r) => r.first >= open).length;          // 열리기 전에 도착 → 거부
    const lastLate = rows.filter((r) => r.last >= open);                     // 닫힌 뒤 도착 → 거부
    const lateMs = lastLate.map((r) => r.last - open);
    const graceAccepted = rows.filter((r) => r.last < open + 3000).length;
    console.log(`지연 ${latency}ms ${mode}: 처음 누름 거부 ${firstEarly}/${reps} (도착 위치 ${rows.map((r) => r.first).join(',')}) | 마감 직전 누름 거부 ${lastLate.length}/${reps} (도착 위치 ${rows.map((r) => r.last).join(',')}, 늦은 정도 ${lateMs.join(',') || '-'}ms) | 3초 유예였다면 통과 ${graceAccepted}/${reps}`);
  }
}
ws.close(); chrome.kill();
