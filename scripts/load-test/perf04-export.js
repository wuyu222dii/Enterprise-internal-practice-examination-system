// PERF-04 and the CAP-01 score summary both use the independent 2,000 x 10 result fixture.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { BASE, EXAM_ID, jsonHeaders, loginAdmin, observe } from './lib/capacity.js';

// Existing isolated samples prepared before the fixture change have a different known distribution.
const legacy = __ENV.LEGACY_EXPORT_FIXTURE === '1';
const summaryDuration = new Trend('score_summary_duration', true);
const exportDuration = new Trend('export_total_duration_ms', true);
const downloadDuration = new Trend('export_download_duration_ms', true);
const verified = new Counter('completed_exports');

export const options = {
  scenarios: {
    export: { executor: 'shared-iterations', vus: 1, iterations: 1, maxDuration: '10m' },
  },
  maxRedirects: 0,
  thresholds: {
    score_summary_duration: ['p(95)<=3000'],
    export_total_duration_ms: ['max<=300000'],
    completed_exports: ['count==1'],
    checks: ['rate==1'],
    service_failures: ['rate<=0.001'],
  },
};

export default function () {
  const token = loginAdmin();
  if (!check(token, { 'capacity admin signed in': Boolean })) return;
  const headers = jsonHeaders(token);
  for (let i = 0; i < 20; i++) {
    const summary = observe(http.get(`${BASE}/admin/exams/${EXAM_ID}/scores/summary`, {
      headers, tags: { name: 'scoreSummary' },
    }));
    summaryDuration.add(summary.timings.duration);
    const data = summary.status === 200 && summary.json('data');
    if (!check(data, { 'official scores match 2000 x 10 fixture': d =>
        d?.examId === EXAM_ID && d.participation?.assignedCount === 2000
        && d.participation.completedCount === 2000 && d.attemptCount === 20000
        && d.results?.officialValidCount === 2000 && d.results.passedCount === (legacy ? 1960 : 2000)
        && d.results.averageScore === (legacy ? 82.6 : 79.5) && d.results.minScore === (legacy ? 59 : 60) && d.results.maxScore === 99 })) return;
  }

  const started = Date.now();
  const create = observe(http.post(`${BASE}/admin/exams/${EXAM_ID}/exports`, null, {
    headers, tags: { name: 'createExport' },
  }));
  if (!check(create, { 'export accepted': r => r.status === 202 })) return;
  const jobId = create.json('data.jobId');
  let status;
  while (Date.now() - started < 300000) {
    const job = observe(http.get(`${BASE}/admin/exports/${jobId}`, { headers, tags: { name: 'pollExport' } }));
    if (!check(job, { 'job readable': r => r.status === 200 && r.json('data.jobId') === jobId })) return;
    status = job.json('data.status');
    if (status === 'completed' || status === 'failed') break;
    sleep(1);
  }
  exportDuration.add(Date.now() - started);
  if (!check(status, { 'export completed': s => s === 'completed' })) return;

  const workbook = observe(http.get(`${BASE}/admin/exports/${jobId}/download`, {
    headers, tags: { name: 'downloadExport' }, responseType: 'binary',
  }));
  downloadDuration.add(workbook.timings.duration);
  if (!check(workbook, { 'nonempty workbook': r => r.status === 200 && r.body?.byteLength > 0 })) return;
  verified.add(1);
  console.log(`job=${jobId}`);
}
