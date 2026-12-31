// All capacity scenarios operate on dedicated synthetic employees and published exams.
import http from 'k6/http';
import { Counter, Rate } from 'k6/metrics';

export const BASE = __ENV.BASE_URL || 'http://localhost:8088/api/v1';
export const EXAM_ID = __ENV.EXAM_ID || '';
export const CAPACITY_PASSWORD = __ENV.CAPACITY_PASSWORD || 'Admin@123';
export const ASSIGNEE_COUNT = 2000;
export const PAPER_SIZE = 100;

if (!/^exm_[a-zA-Z0-9_-]+$/.test(EXAM_ID) || EXAM_ID === 'exm_demo') {
  throw new Error('Specify the isolated EXAM_ID from setup-capacity-exam.sh');
}

const serviceFailures = new Rate('service_failures');
const businessRejections = new Counter('business_rejections');

// Keep known application refusals separate. A gateway error or an unexpected response is a failure.
export function observe(res) {
  if (res.status >= 200 && res.status < 300) {
    serviceFailures.add(false);
  } else {
    let code;
    if ([401, 403, 409, 422].includes(res.status)) {
      try { code = res.json('error.code'); } catch (_) { /* non-JSON response */ }
    }
    if (code) businessRejections.add(1, { code });
    else serviceFailures.add(true);
    if (!code || !['ANS_IN_OBSERVATION', 'ANS_ATTEMPT_TERMINATED'].includes(code)) {
      console.error(`${res.request.tags?.name || res.request.method} status=${res.status} code=${code || res.error_code} vu=${__VU}`);
    }
  }
  return res;
}

export function jsonHeaders(token) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

function idempotencyHeaders(token) {
  return { ...jsonHeaders(token), 'Idempotency-Key': `${__VU}-${__ITER}-${Date.now()}` };
}

export function employeeNo(index) {
  if (!Number.isInteger(index) || index < 1 || index > ASSIGNEE_COUNT) throw new Error('Invalid CAP employee index');
  return `CAP${String(index).padStart(5, '0')}`;
}

export function employeeNoForVu() {
  return employeeNo(__VU);
}

export function login(no, password = CAPACITY_PASSWORD, clientType = 'examWeb') {
  const headers = { 'Content-Type': 'application/json' };
  if (__ENV.RUN_ID) headers['X-Request-Id'] = `${__ENV.RUN_ID}-${no}`;
  const res = observe(http.post(
    `${BASE}/auth/login`,
    JSON.stringify({ employeeNo: no, password, clientType }),
    { headers, redirects: 0, tags: { name: 'login' } },
  ));
  const data = res.status === 200 && res.json('data');
  return data?.session?.employeeNo === no ? data.token : null;
}

export function loginAdmin() {
  return login('CAPADMIN', __ENV.ADMIN_PASSWORD || 'Admin@123', 'adminWeb');
}

export function startOrResumeAttempt(token, resumeOnly = false) {
  const active = observe(http.get(`${BASE}/exams/${EXAM_ID}/active-attempt`, {
    headers: jsonHeaders(token), tags: { name: 'activeAttempt' },
  }));
  if (active.status !== 200) return { attemptId: null, res: active };
  const attemptId = active.json('data.attemptId');
  if (attemptId || resumeOnly) return { attemptId, res: active, resumed: Boolean(attemptId) };
  const res = observe(http.post(`${BASE}/exams/${EXAM_ID}/attempts`, null, {
    headers: idempotencyHeaders(token), tags: { name: 'startAttempt' },
  }));
  const data = res.status === 200 && res.json('data');
  const valid = data?.attemptNumber === 1 && data.attemptStatus === 'inProgress'
    && data.paper?.attemptId === data.attemptId && data.paper.items.length === PAPER_SIZE;
  return { attemptId: valid ? data.attemptId : null, res, resumed: false };
}

export function getPaperItems(token, attemptId) {
  const res = observe(http.get(`${BASE}/attempts/${attemptId}/paper`, {
    headers: jsonHeaders(token), tags: { name: 'paper' },
  }));
  const paper = res.status === 200 && res.json('data');
  const items = paper?.attemptId === attemptId ? paper.items : [];
  return { items: items.length === PAPER_SIZE ? items : [], res };
}

export function getDetail(token, attemptId) {
  const res = observe(http.get(`${BASE}/attempts/${attemptId}`, {
    headers: jsonHeaders(token), tags: { name: 'pollAttempt' },
  }));
  return res.status === 200 && res.json('data');
}

export function saveAnswer(token, attemptId, itemId, answerVersion, value = 'B') {
  return observe(http.put(
    `${BASE}/attempts/${attemptId}/answers/${itemId}`,
    JSON.stringify({ answer: [value], answerVersion }),
    { headers: jsonHeaders(token), tags: { name: 'saveAnswer' } },
  ));
}

export function confirmed(res, itemId, version) {
  const data = res.status === 200 && res.json('data');
  return data?.saveStatus === 'saved' && data.itemId === itemId
    && data.confirmedVersion === version && Boolean(data.confirmedAt);
}

export function submitAttempt(token, attemptId) {
  return observe(http.post(
    `${BASE}/attempts/${attemptId}/submit`, JSON.stringify({ reason: 'manual' }),
    { headers: idempotencyHeaders(token), tags: { name: 'submit' } },
  ));
}
