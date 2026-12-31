// Fresh, distinct employees. Keep login and checking for an active attempt out of the API timer.
import { check } from 'k6';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';
import { employeeNo, login, startOrResumeAttempt, submitAttempt } from './lib/capacity.js';

const count = Number(__ENV.RATE || 500);
const phase = __ENV.PHASE || 'open';
if (!['open', 'submit'].includes(phase)) throw new Error('Use PHASE=open or submit');

const duration = new Trend(phase === 'open' ? 'attempt_start_duration' : 'attempt_submit_duration', true);
const completed = new Counter('burst_completed');
export const options = {
  scenarios: {
    burst: {
      // Leave five seconds for the last requests to finish within the 60-second window.
      executor: 'constant-arrival-rate', rate: count, timeUnit: '55s', duration: '55s',
      preAllocatedVUs: Math.min(120, count), maxVUs: count, gracefulStop: '5s',
    },
  },
  maxRedirects: 0,
  thresholds: {
    [duration.name]: ['p(95)<=3000'],
    burst_completed: [`count==${count}`],
    service_failures: ['rate<=0.001'],
    checks: ['rate==1'],
    dropped_iterations: ['count==0'],
  },
};

export default function () {
  const index = exec.scenario.iterationInTest;
  if (index >= count) return;
  const token = login(employeeNo(index + 1));
  if (!check(token, { 'employee signed in': Boolean })) return;
  const { attemptId, res, resumed } = startOrResumeAttempt(token, phase === 'submit');
  if (!check(attemptId, {
    'expected new or previously prepared attempt': id => Boolean(id) && resumed === (phase === 'submit'),
  })) return;
  const result = phase === 'open' ? res : submitAttempt(token, attemptId);
  if (check(result, { 'confirmed within burst window': r =>
      r.status === 200 && Date.now() - exec.scenario.startTime <= 60000 })) {
    duration.add(result.timings.duration);
    completed.add(1);
  }
}
