// 정각 몰림 기준선: 참가자 N명이 대기하다 정각에 인기 과목을 신청하고, 새로고침을 연타하고, 나머지 과목을 신청한다.
// 실행: k6 run -e VUS=200 -e BASE=http://localhost:8080 experiments/k6/round-spike.js
// 옵션: REFRESH=0 (새로고침 연타 끔), EARLY=3 (정각 전 연타 3번)
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://localhost:8080';
const VUS = Number(__ENV.VUS || 200);
const results = new Counter('apply_result');

export const options = {
  setupTimeout: '300s',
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
  http.post(`${BASE}/nickname`, { nickname: 'host' });
  const set = http.post(`${BASE}/sets`, {
    title: '정각 몰림', skin: 'DKU',
    code: ['H1', 'H2', 'H3', 'H4', 'H5'], division: ['1', '1', '1', '1', '1'],
    name: ['인기 교양', '전공A', '전공B', '전공C', '전공D'], credit: ['3', '3', '3', '3', '3'],
    professor: ['', '', '', '', ''], schedule: ['월1', '화1', '수1', '목1', '금1'],
  });
  const setCode = set.url.split('/sets/')[1];
  const now = JSON.parse(http.get(`${BASE}/api/time`).body).now;
  // 분 단위라 최소 1분 뒤의 다음 분으로 잡는다. VU 참가 시간도 확보한다.
  const round = http.post(`${BASE}/rounds`, { set: setCode, title: '정각 몰림', opensAt: kstLocal(now + 120000), minutes: '2', ratio: '10' });
  const code = round.url.split('/rounds/')[1];
  const status = JSON.parse(http.get(`${BASE}/api/rounds/${code}/status`).body);
  const play = http.get(`${BASE}/rounds/${code}/play`).body;
  const courseIds = [...play.matchAll(/data-course-id="(\d+)"/g)].map((m) => m[1]);
  return { code, opensAt: status.opensAt, courseIds };
}

function serverNow() {
  return JSON.parse(http.get(`${BASE}/api/time`, { tags: { name: 'time' } }).body).now;
}

export default function (data) {
  http.post(`${BASE}/nickname`, { nickname: `u${__VU}` }, { tags: { name: 'nickname' } });
  http.post(`${BASE}/rounds/${data.code}/join`, {}, { tags: { name: 'join' } });
  // 대기실: 5초마다 상태 조회, 정각 10초 전에 수강신청 화면으로 이동
  let offset = serverNow() - Date.now();
  while (data.opensAt - (Date.now() + offset) > 10000) {
    http.get(`${BASE}/api/rounds/${data.code}/status`, { tags: { name: 'status' } });
    sleep(5);
  }
  http.get(`${BASE}/rounds/${data.code}/play`, { tags: { name: 'play' } });
  // 정각 전 연타 (EARLY=3 이면 정각 0.9, 0.6, 0.3초 전 근처에 한 번씩. 기본 0 = 끔)
  const early = Number(__ENV.EARLY ?? 0);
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
  const refreshes = Number(__ENV.REFRESH ?? 3);
  for (let i = 0; i < refreshes; i++) {     // 새로고침 연타 (REFRESH=0 이면 끔)
    http.get(`${BASE}/rounds/${data.code}/play`, { tags: { name: 'play_refresh' } });
  }
  for (const id of data.courseIds.slice(1, 3)) apply(id);
}
