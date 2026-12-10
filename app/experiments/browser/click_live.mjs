// sugang-live 단국대 화면(기록 모드)에서 5과목을 일정 간격으로 더블클릭할 때, 누른 과목이 몇 개나 실제 요청이 되는지 잰다.
// 사람 흉내: 알림창이 떠 있으면 먼저 "확인"을 누르고 다음 과목을 더블클릭한다.
// 사용: node click_live.mjs <지연ms> <간격ms,...> <반복수>
import { spawn } from 'node:child_process';
const [latency = '0', intervalsArg = '300', repeatArg = '3'] = process.argv.slice(2);
const BASE = 'http://localhost:8080';
const chrome = spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ['--headless=new', '--remote-debugging-port=9334', '--user-data-dir=/tmp/claude-502/click-live-profile', 'about:blank'], { stdio: 'ignore' });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
for (let i = 0; i < 50; i++) { try { await fetch('http://127.0.0.1:9334/json/version'); break; } catch { await sleep(200); } }
const pages = await (await fetch('http://127.0.0.1:9334/json/list')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((r) => (ws.onopen = r));
let id = 0, posts = 0;
const pending = new Map();
ws.onmessage = (e) => { const m = JSON.parse(e.data);
  if (m.method === 'Network.requestWillBeSent' && m.params.request.method === 'POST' && /\/api\/attempts\/\d+\/apply/.test(m.params.request.url)) posts++;
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
const send = (method, params = {}) => new Promise((r) => { const i = ++id; pending.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
const evaluate = async (expression) => { const m = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (m.result.exceptionDetails) throw new Error(JSON.stringify(m.result.exceptionDetails)); return m.result.result.value; };
await send('Network.enable'); await send('Page.enable');
await send('Emulation.setDeviceMetricsOverride', { width: 1400, height: 1400, deviceScaleFactor: 1, mobile: false });
await send('Page.navigate', { url: BASE + '/' }); await sleep(1000);
if (Number(latency) > 0) await send('Network.emulateNetworkConditions', { offline: false, latency: Number(latency), downloadThroughput: -1, uploadThroughput: -1 });

const setup = `(async () => {
  const form = (o) => Object.entries(o).flatMap(([k, v]) => [].concat(v).map((x) => encodeURIComponent(k) + '=' + encodeURIComponent(x))).join('&');
  const post = (url, body) => fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: form(body) });
  await post('/nickname', { nickname: 'bot' + Math.floor(Math.random() * 1e6) });
  const set = await post('/sets', { title: '클릭 측정', skin: 'DKU',
    code: ['K1', 'K2', 'K3', 'K4', 'K5'], division: ['1', '1', '1', '1', '1'], name: ['가', '나', '다', '라', '마'],
    credit: ['3', '3', '3', '3', '3'], professor: ['', '', '', '', ''], schedule: ['월1', '화1', '수1', '목1', '금1'] });
  const attempt = await post(new URL(set.url).pathname + '/attempts', {});
  return new URL(attempt.url).pathname;
})()`;
const clickLoop = (intervalMs) => `(async () => {
  const opensAt = Number(document.getElementById('planner').dataset.opensAt);
  while (ServerClock.now() < opensAt + 50) await new Promise((r) => setTimeout(r, 20));
  const rows = [...document.querySelectorAll('#courseTbody tr.course-row')];
  const visibleDialog = () => [...document.querySelectorAll('.ui-dialog')].find((el) => getComputedStyle(el).display !== 'none');
  const log = [];
  const t0 = performance.now();
  for (let i = 0; i < 5; i++) {
    while (performance.now() < t0 + i * ${intervalMs}) await new Promise((r) => setTimeout(r, 1));
    const dlg = visibleDialog();
    if (dlg) { dlg.querySelector('.ui-dialog-buttonpane button').click(); log.push('close'); }
    rows[i].scrollIntoView({ block: 'center' });
    const rect = rows[i].getBoundingClientRect();
    const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
    if (hit && rows[i].contains(hit)) { rows[i].dispatchEvent(new MouseEvent('dblclick', { bubbles: true })); log.push('dbl' + (i + 1)); }
    else log.push('blocked' + (i + 1));
  }
  return log.join(' ');
})()`;
const closeDialogs = `(() => { const d = [...document.querySelectorAll('.ui-dialog')].find((el) => getComputedStyle(el).display !== 'none');
  if (d) { d.querySelector('.ui-dialog-buttonpane button').click(); return 1; } return 0; })()`;

console.log(`latency=${latency}ms`);
for (const interval of intervalsArg.split(',').map(Number)) {
  for (let k = 0; k < Number(repeatArg); k++) {
    await send('Page.navigate', { url: BASE + '/' }); await sleep(800);
    const attemptPath = await evaluate(setup);
    await send('Page.navigate', { url: BASE + attemptPath }); await sleep(1500 + Number(latency) * 3);
    posts = 0;
    const log = await evaluate(clickLoop(interval));
    for (let s = 0; s < 30; s++) { await sleep(250); try { await evaluate(closeDialogs); } catch (e) { /* 결과 화면으로 넘어감 */ } }
    await send('Page.navigate', { url: BASE + attemptPath + '/result' }); await sleep(1000 + Number(latency) * 2);
    const text = await evaluate('document.body.innerText');
    const m = text.match(/(\d+)\/5과목/);
    console.log(`interval=${interval}ms success=${m ? m[1] : '?'}/5 applyPosts=${posts} ${log}`);
  }
}
ws.close(); chrome.kill();
