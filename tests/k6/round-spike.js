// 정각 몰림 기준선: 참가자 N명이 대기하다 정각에 인기 과목을 신청하고, 새로고침을 연타하고, 나머지 과목을 신청한다.
// 실행: k6 run -e VUS=200 -e BASE=http://localhost:8080 tests/k6/round-spike.js
// 옵션: REFRESH=0 (새로고침 연타 끔), EARLY=3 (정각 전 연타 3번)
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://localhost:8080';
const VUS = Number(__ENV.VUS || 200);
const PREPARE_S2 = __ENV.S2_PREPARE === '1';
const FIXED_S2 = Boolean(__ENV.S2_ROUND);
const STATUS_POLLS = 10;
// Nickname and join each include a redirect. Clock, play, three applies
// and three refreshes account for the other eight requests.
const S2_REQUESTS_PER_VU = STATUS_POLLS + 12;
const results = new Counter('apply_result');

export const options = PREPARE_S2 ? { vus: 1, iterations: 1 } : {
  setupTimeout: '300s',
  ...(FIXED_S2 ? { maxRedirects: 0 } : {}),
  // 태그별 수치를 요약에 보이게 하려고 느슨한 기준을 건다(합격 기준이 아니다).
  thresholds: {
    'http_req_duration{name:apply}': ['p(95)<60000'],
    'http_req_duration{name:play}': ['p(95)<60000'],
    'http_req_duration{name:play_refresh}': ['p(95)<60000'],
    'http_req_duration{name:status}': ['p(95)<60000'],
    'http_req_duration{name:apply_early}': ['p(95)<60000'],
    'apply_result{result:TOO_EARLY}': ['count>=0'],
    'apply_result{result:SUCCESS}': ['count>=0'],
    'apply_result{result:FULL}': ['count>=0'],
    ...(FIXED_S2 ? {
      http_reqs: [`count==${VUS * S2_REQUESTS_PER_VU}`],
      iterations: [`count==${VUS}`],
      apply_result: [`count==${3 * VUS}`],
    } : {}),
  },
  scenarios: {
    round: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: '6m' },
  },
};

function kstLocal(ms) {
  // 라운드 생성 폼은 한국 시간 datetime-local(분 단위)을 받는다.
  const d = new Date(ms + 9 * 3600 * 1000);
  return d.toISOString().slice(0, 16);
}

export function setup() {
  if (FIXED_S2) {
    const round = JSON.parse(__ENV.S2_ROUND);
    if (!round.code || !Number.isFinite(round.opensAt) || !Array.isArray(round.courseIds) || round.courseIds.length < 3) {
      throw new Error('Invalid S2 round fixture');
    }
    return round;
  }

  http.post(`${BASE}/nickname`, { nickname: 'host' });
  const set = http.post(`${BASE}/sets`, {
    title: '정각 몰림', skin: 'DKU',
    code: ['H1', 'H2', 'H3', 'H4', 'H5'], division: ['1', '1', '1', '1', '1'],
    name: ['인기 교양', '전공A', '전공B', '전공C', '전공D'], credit: ['3', '3', '3', '3', '3'],
    professor: ['', '', '', '', ''], schedule: ['월1', '화1', '수1', '목1', '금1'],
  });
  const setCode = set.url.split('/sets/')[1];
  const now = JSON.parse(http.get(`${BASE}/api/time`).body).now;
  // 라운드 시작은 분 단위다. 고정 측정은 별도 k6 실행을 위한 여유 시간을 둔다.
  const lead = PREPARE_S2 ? 180000 : 120000;
  const round = http.post(`${BASE}/rounds`, { set: setCode, title: '정각 몰림', opensAt: kstLocal(now + lead), minutes: '2', ratio: '10' });
  const code = round.url.split('/rounds/')[1];
  const status = JSON.parse(http.get(`${BASE}/api/rounds/${code}/status`).body);
  const play = http.get(`${BASE}/rounds/${code}/play`).body;
  const courseIds = [...play.matchAll(/data-course-id="(\d+)"/g)].map((m) => m[1]);
  const data = { code, opensAt: status.opensAt, courseIds };
  if (PREPARE_S2) console.log(`S2_FIXTURE:${JSON.stringify(data)}`);
  return data;
}

function serverNow() {
  return JSON.parse(http.get(`${BASE}/api/time`, { tags: { name: 'time' } }).body).now;
}

export default function (data) {
  if (PREPARE_S2) return;
  const redirect = FIXED_S2 ? { redirects: 1 } : {};
  http.post(`${BASE}/nickname`, { nickname: `u${__VU}` }, { ...redirect, tags: { name: 'nickname' } });
  http.post(`${BASE}/rounds/${data.code}/join`, {}, { ...redirect, tags: { name: 'join' } });
  // 대기실: 5초마다 상태 조회, 정각 10초 전에 수강신청 화면으로 이동
  const offset = serverNow() - Date.now();
  const untilOpen = () => data.opensAt - (Date.now() + offset);
  const pollStatus = () => http.get(`${BASE}/api/rounds/${data.code}/status`, { tags: { name: 'status' } });
  if (FIXED_S2) {
    // Poll ten times in 5 s slots. Spread users within a slot so that
    // waiting-room polling does not introduce another simultaneous spike.
    const pollJitter = (__VU % 100) * 35;
    for (let slot = STATUS_POLLS - 1; slot >= 0; slot--) {
      const wait = untilOpen() - 20000 - slot * 5000 + pollJitter;
      if (wait > 0) sleep(wait / 1000);
      pollStatus();
    }
    const waitForPlay = untilOpen() - 10000 + pollJitter;
    if (waitForPlay > 0) sleep(waitForPlay / 1000);
  } else {
    while (untilOpen() > 10000) {
      pollStatus();
      sleep(5);
    }
  }
  http.get(`${BASE}/rounds/${data.code}/play`, { tags: { name: 'play' } });
  // 정각 전 연타 (EARLY=3 이면 정각 0.9, 0.6, 0.3초 전 근처에 한 번씩. 기본 0 = 끔)
  const early = FIXED_S2 ? 0 : Number(__ENV.EARLY ?? 0);
  for (let i = early; i >= 1; i--) {
    const until = data.opensAt - i * 300 + Math.random() * 100 - (Date.now() + offset);
    if (until > 0) sleep(until / 1000);
    const r = http.post(`${BASE}/api/rounds/${data.code}/apply?courseId=${data.courseIds[0]}`, null, { tags: { name: 'apply_early' } });
    if (r.status === 200) results.add(1, { result: JSON.parse(r.body).result, phase: 'early' });
  }
  // 정각에 맞춰 대기 (사람마다 0~300ms 차이)
  const wait = data.opensAt - (Date.now() + offset) + Math.random() * 300;
  if (wait > 0) sleep(wait / 1000);
  const apply = (courseId) => {
    const r = http.post(`${BASE}/api/rounds/${data.code}/apply?courseId=${courseId}`, null, { tags: { name: 'apply' } });
    const ok = check(r, { 'apply 200': (x) => x.status === 200 });
    if (ok) results.add(1, { result: JSON.parse(r.body).result });
  };
  apply(data.courseIds[0]);                 // 모두가 같은 인기 과목부터
  const refreshes = FIXED_S2 ? 3 : Number(__ENV.REFRESH ?? 3);
  for (let i = 0; i < refreshes; i++) {     // 새로고침 연타 (REFRESH=0 이면 끔)
    http.get(`${BASE}/rounds/${data.code}/play`, { tags: { name: 'play_refresh' } });
  }
  for (const id of data.courseIds.slice(1, 3)) apply(id);
}
