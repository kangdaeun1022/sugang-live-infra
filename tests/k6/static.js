// Static assets through the LB at a constant rate. Run the same script with proxy_cache off and on (scripts/cache-test.sh).
import http from 'k6/http';
import { check } from 'k6';
const BASE = __ENV.BASE || 'http://10.0.11.209'; // pass -e BASE=http://<lb_ip> after a rebuild
const PATHS = ['/app.css', '/clock.js', '/card.js', '/lobby.js', '/practice.js', '/dku-extra.css',
  '/dku/style.min.css', '/dku/jquery-ui.min.css', '/dku/dialog-theme.css', '/dku/common.js',
  '/dku/jquery-1.11.1.min.js', '/dku/jquery-ui.min.js', '/dku/top_logo.png'];
export const options = {
  scenarios: { static: { executor: 'constant-arrival-rate', rate: Number(__ENV.RATE || 400), timeUnit: '1s',
    duration: __ENV.DUR || '60s', preAllocatedVUs: 100, maxVUs: 600 } },
  thresholds: { http_req_failed: ['rate<0.001'] },
};
export default function () {
  const r = http.get(`${BASE}${PATHS[Math.floor(Math.random() * PATHS.length)]}`, { tags: { name: 'static' } });
  check(r, { ok: (x) => x.status === 200 });
}
