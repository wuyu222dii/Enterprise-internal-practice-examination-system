import http from 'k6/http';
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const burst = __ENV.LOGIN_BURST === '1';
const launched = new Trend('login_launch_ms', true);
const elapsed = new Trend('login_elapsed_ms', true);
const verified = new Counter('verified_users');

export const options = burst ? {
  scenarios: { login: { executor: 'per-vu-iterations', vus: 500, iterations: 1 } },
  maxRedirects: 0,
  thresholds: {
    login_launch_ms: ['max<1000'],
    verified_users: ['count==500'],
    http_req_failed: ['rate==0'],
  },
} : {
  vus: 10,
  duration: '30s',
};

const BASE = __ENV.BASE_URL || 'http://localhost:8088/api/v1';

export default function () {
  const employeeNo = burst ? `CAP${String(__VU).padStart(5, '0')}` : (__ENV.ADMIN_NO || 'ADMIN001');
  const headers = { 'Content-Type': 'application/json' };
  if (burst && __ENV.RUN_ID) headers['X-Request-Id'] = `${__ENV.RUN_ID}-${__VU}`;
  const started = Date.now();
  if (burst) launched.add(started - exec.scenario.startTime);
  const loginRes = http.post(
    `${BASE}/auth/login`,
    JSON.stringify({
      employeeNo,
      password: (burst ? __ENV.CAPACITY_PASSWORD : __ENV.ADMIN_PASSWORD) || 'Admin@123',
      clientType: burst ? 'examWeb' : 'adminWeb',
    }),
    { headers },
  );
  if (!burst) {
    check(loginRes, { 'login status 200': (r) => r.status === 200 });
    sleep(1);
    return;
  }

  elapsed.add(Date.now() - started);
  const data = loginRes.status === 200 && loginRes.json('data');
  const signedIn = check(data, {
    'login matches employee': (d) => d?.token && d.session?.employeeNo === employeeNo,
  });
  const session = signedIn && http.get(`${BASE}/auth/session`, {
    headers: { Authorization: `Bearer ${data.token}` },
  });
  const matches = check(session, {
    'session matches employee': (r) => r.status === 200 && r.json('data.session.employeeNo') === employeeNo,
  });
  verified.add(matches ? 1 : 0);
}
