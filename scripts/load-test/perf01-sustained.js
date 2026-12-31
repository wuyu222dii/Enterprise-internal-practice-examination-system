// Each employee signs in exactly once. A failed login or resumed paper invalidates the run.
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';
import {
  confirmed, employeeNoForVu, getDetail, getPaperItems, login, saveAnswer, startOrResumeAttempt,
} from './lib/capacity.js';

const VUS = Number(__ENV.VUS || 500);
const duration = /^(\d+)([smh])$/.exec(__ENV.DURATION || '30m');
if (!duration || Number(duration[1]) === 0) throw new Error('DURATION must be positive, e.g. 100s or 30m');
const seconds = Number(duration[1]) * { s: 1, m: 60, h: 3600 }[duration[2]];
const saveEvery = Number(__ENV.SAVE_INTERVAL_SECONDS || 20);
if (!Number.isInteger(saveEvery) || saveEvery < 1) throw new Error('Invalid SAVE_INTERVAL_SECONDS');

const saveDuration = new Trend('answer_save_duration', true);
const firstSaveDuration = new Trend('first_answer_save_duration', true);
const loginLaunch = new Trend('login_launch_ms', true);
const loginElapsed = new Trend('login_elapsed_ms', true);
const newPapers = new Counter('new_papers');
const firstSaved = new Counter('first_answers_confirmed');
const saves = new Counter('answers_confirmed');
const saveFailures = new Rate('answer_save_failures');
const sessionFailures = new Rate('session_setup_failures');
const finished = new Counter('verified_employees');

export const options = {
  scenarios: {
    sustained: {
      executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: `${seconds + 120}s`,
    },
  },
  maxRedirects: 0,
  thresholds: {
    login_launch_ms: ['max<1000'],
    new_papers: [`count==${VUS}`],
    first_answers_confirmed: [`count==${VUS}`],
    verified_employees: [`count==${VUS}`],
    answers_confirmed: [`count>=${VUS * Math.ceil(seconds / saveEvery)}`],
    answer_save_duration: ['p(95)<=1000'],
    answer_save_failures: ['rate==0'],
    session_setup_failures: ['rate==0'],
    service_failures: ['rate<=0.001'],
    checks: ['rate==1'],
  },
};

export default function () {
  const launched = Date.now();
  loginLaunch.add(launched - exec.scenario.startTime);
  const token = login(employeeNoForVu());
  loginElapsed.add(Date.now() - launched);
  const opened = token && startOrResumeAttempt(token);
  const items = opened?.attemptId && !opened.resumed && getPaperItems(token, opened.attemptId).items;
  const ready = check(items, { 'new complete paper': (paper) => Boolean(paper?.length) });
  sessionFailures.add(!ready);
  newPapers.add(ready ? 1 : 0);
  if (!ready) return;

  const { attemptId } = opened;
  const versions = new Map();
  const start = Date.now();
  // Full runs require 30 minutes of overlap. Allow the login queue one minute before that window.
  const commonStart = exec.scenario.startTime + 60000;
  if (seconds >= 1800 && !check(start, { 'ready before common window': t => t <= commonStart })) return;
  const end = (seconds >= 1800 ? commonStart : start) + seconds * 1000;
  let nextSave = start;
  let nextPoll = Math.min(start + 10000, end);
  let index = 0;
  while (true) {
    sleep(Math.max(0, Math.min(nextPoll, nextSave) - Date.now()) / 1000);
    if (nextPoll <= nextSave) {
      const detail = getDetail(token, attemptId);
      const matches = check(detail, {
        'same attempt and all confirmed versions recovered': d => d?.attemptId === attemptId
          && d.attemptStatus === 'inProgress' && d.confirmedAnswers?.length === versions.size
          && d.confirmedAnswers.every(a => a.saveStatus === 'saved'
            && a.confirmedVersion === versions.get(a.itemId) && a.answer?.length === 1 && a.answer[0] === 'B'),
      });
      if (!matches) return;
      if (nextPoll === end) break;
      nextPoll = Math.min(nextPoll + 10000, end);
      continue;
    }

    const { itemId } = items[index % items.length];
    const version = (versions.get(itemId) || 0) + 1;
    const res = saveAnswer(token, attemptId, itemId, version);
    const saved = confirmed(res, itemId, version);
    saveFailures.add(!saved);
    if (!check(saved, { 'matching saved item, version and confirmation time': v => v })) return;
    versions.set(itemId, version);
    saves.add(1);
    saveDuration.add(res.timings.duration);
    if (index === 0) {
      firstSaved.add(1);
      firstSaveDuration.add(res.timings.duration);
    }
    index++;
    nextSave += saveEvery * 1000;
  }
  finished.add(1);
}
