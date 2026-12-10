// Constant RATE req/s (default 150) against read paths. Used to watch errors while a fault is injected (S1).
import http from 'k6/http';
import { check } from 'k6';
const BASE = __ENV.BASE || 'http://10.0.11.209'; // pass -e BASE=http://<lb_ip> after a rebuild
export const options = {
  scenarios: { steady: { executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 150), timeUnit: '1s',
    duration: __ENV.DUR || '180s', preAllocatedVUs: 200, maxVUs: 900 } },
  thresholds: { http_req_failed: ['rate<0.01'] },
};
export default function () {
  const r = http.get(`${BASE}${Math.random() < 0.5 ? '/api/time' : '/battle'}`, { timeout: '5s' });
  check(r, { ok: (x) => x.status === 200 });
}
