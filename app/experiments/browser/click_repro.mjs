// 기존 수강신청 화면에서 5과목을 일정 간격으로 연달아 더블클릭했을 때 몇 과목이 실제로 신청되는지 잰다.
// 사용: node click_repro.mjs <지연ms> <간격ms,간격ms,...> <반복수>
import { spawn } from 'node:child_process';

const [latency = '0', intervalsArg = '300,100', repeatArg = '3'] = process.argv.slice(2);
const BASE = 'http://localhost:8090';
const chrome = spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ['--headless=new', '--remote-debugging-port=9333', '--user-data-dir=/tmp/claude-502/click-repro-profile', 'about:blank'],
  { stdio: 'ignore' });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let version;
for (let i = 0; i < 50 && !version; i++) {
  try { version = await (await fetch('http://127.0.0.1:9333/json/version')).json(); } catch { await sleep(200); }
}
const pages = await (await fetch('http://127.0.0.1:9333/json/list')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((r) => (ws.onopen = r));
let id = 0;
const pending = new Map();
let posts = 0;
ws.onmessage = (e) => { const m = JSON.parse(e.data);
  if (m.method === 'Network.requestWillBeSent' && m.params.request.method === 'POST' && m.params.request.url.includes('saveTkcrsApl.do')) posts++;
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
const evaluate = async (expression) => {
  const m = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (m.result.exceptionDetails) throw new Error(JSON.stringify(m.result.exceptionDetails));
  return m.result.result.value;
};

await send('Network.enable');
await send('Page.enable');
await send('Page.navigate', { url: BASE + '/login' });
await sleep(1500);
if (Number(latency) > 0) {
  await send('Network.emulateNetworkConditions', { offline: false, latency: Number(latency), downloadThroughput: -1, uploadThroughput: -1 });
}

const harness = `(async (intervalMs) => {
  const sid = 'T' + intervalMs + '_' + Date.now() + Math.random().toString(36).slice(2, 6);
  await fetch('/login', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: 'studentId=' + sid + '&password=1234' });
  const frame = document.createElement('iframe');
  frame.style.width = '1300px'; frame.style.height = '800px';
  document.body.appendChild(frame);
  await new Promise((r) => { frame.onload = r; frame.src = '/'; });
  const loads = [];
  frame.onload = () => loads.push(performance.now());
  const clicks = [];
  const t0 = performance.now();
  for (let i = 0; i < 5; i++) {
    const target = t0 + i * intervalMs;
    while (performance.now() < target) await new Promise((r) => setTimeout(r, 1));
    const doc = frame.contentDocument;
    const input = doc && doc.querySelector('input[name="courseId"][value="' + (i + 1) + '"]');
    const row = input && input.closest('tr');
    const $ = frame.contentWindow && frame.contentWindow.jQuery;
    const tbody = doc && doc.querySelector('#tabs-1 tbody');
    const bound = !!($ && tbody && $._data(tbody, 'events') && $._data(tbody, 'events').dblclick);
    if (row) { row.dispatchEvent(new MouseEvent('dblclick', { bubbles: true })); clicks.push(bound ? 'ok' : 'unbound'); }
    else clicks.push('no-row');
  }
  await new Promise((r) => setTimeout(r, 6000));
  const html = await (await fetch('/')).text();
  const applied = (html.match(/data-course-id=/g) || []).length;
  frame.remove();
  return { applied, reloads: loads.length, firstReloadMs: loads.length ? Math.round(loads[0] - t0) : null, clicks: clicks.join(',') };
})`;

console.log(`latency=${latency}ms (CDP network emulation)`);
for (const interval of intervalsArg.split(',').map(Number)) {
  const rows = [];
  for (let k = 0; k < Number(repeatArg); k++) { posts = 0; const r = await evaluate(`${harness}(${interval})`); r.posts = posts; rows.push(r); }
  for (const r of rows) console.log(`interval=${interval}ms applied=${r.applied} postsSent=${r.posts} clicks=${r.clicks}`);
}
ws.close();
chrome.kill();
