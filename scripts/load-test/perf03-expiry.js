// run-full-perf.sh sets a shared future expiry only after every employee has a confirmed answer.
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import {
  confirmed, employeeNoForVu, getDetail, login, saveAnswer, startOrResumeAttempt,
} from './lib/capacity.js';

const count = Number(__ENV.VUS || 500);
const verify = __ENV.CHECK_EXPIRED === '1';
const verified = new Counter('expiry_verified');

export const options = {
  scenarios: {
    expiry: { executor: 'per-vu-iterations', vus: count, iterations: 1, maxDuration: '2m' },
  },
  maxRedirects: 0,
  thresholds: {
    expiry_verified: [`count==${count}`],
    checks: ['rate==1'],
    service_failures: ['rate<=0.001'],
  },
};

export default function () {
  const token = login(employeeNoForVu());
  if (!check(token, { 'signed in': Boolean })) return;
  const { attemptId, res, resumed } = startOrResumeAttempt(token, verify);
  if (!check(attemptId, { 'correct paper for this run': id => Boolean(id) && resumed === verify })) return;
  const { paper, timing } = res.json('data');
  const itemId = paper.items[0].itemId;
  if (!verify) {
    const saved = saveAnswer(token, attemptId, itemId, 1);
    if (check(saved, { 'pre-expiry answer confirmed': r => confirmed(r, itemId, 1) })) verified.add(1);
    return;
  }

  const remaining = Date.parse(timing.expiresAt) - Date.parse(timing.serverNow);
  if (!check(remaining, { 'ready before common expiry': ms => ms > 0 && ms <= 60000 })) return;
  sleep((remaining + 25) / 1000);
  const late = saveAnswer(token, attemptId, itemId, 2, 'A');
  if (!check(late, { 'observation rejects late changes': r =>
      r.status === 409 && r.json('error.code') === 'ANS_IN_OBSERVATION' })) return;
  const detail = getDetail(token, attemptId);
  const first = detail?.confirmedAnswers?.[0];
  if (check(first, { 'original confirmed answer unchanged': a =>
      detail?.inObservation && detail.confirmedAnswers.length === 1 && a?.itemId === itemId
      && a.confirmedVersion === 1 && a.saveStatus === 'saved' && a.answer?.[0] === 'B' })) verified.add(1);
}
