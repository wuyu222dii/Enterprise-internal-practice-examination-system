// Between the two PERF-02 bursts, fill only the papers created in this run.
import { check } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { confirmed, employeeNo, login, saveAnswer, startOrResumeAttempt } from './lib/capacity.js';

const count = Number(__ENV.COUNT || 500);
const prepared = new Counter('papers_prepared');
export const options = {
  scenarios: {
    prepare: {
      executor: 'shared-iterations', vus: Math.min(count, 50), iterations: count, maxDuration: '30m',
    },
  },
  thresholds: { papers_prepared: [`count==${count}`], checks: ['rate==1'] },
};

export default function () {
  const token = login(employeeNo(exec.scenario.iterationInTest + 1));
  if (!check(token, { 'signed in': Boolean })) return;
  const { attemptId, res } = startOrResumeAttempt(token, true);
  if (!check(attemptId, { 'resumed existing attempt': Boolean })) return;
  const items = res.json('data.paper.items');
  if (!check(items, { '100 items': a => a?.length === 100 })) return;
  for (const { itemId } of items) {
    const saved = saveAnswer(token, attemptId, itemId, 1);
    if (!check(saved, { 'answer confirmed': r => confirmed(r, itemId, 1) })) return;
  }
  prepared.add(1);
}
