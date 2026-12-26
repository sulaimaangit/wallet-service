// Random transfers between accounts, as fast as 50 users can. One request in ten is sent twice
// with the same key, as an app does when it gets no answer. ACCOUNTS=2 makes everyone wait for
// the same two rows.
import http from 'k6/http';
import { check } from 'k6';

const TARGET = __ENV.TARGET;
const ACCOUNTS = Number(__ENV.ACCOUNTS || 1000);
const json = { 'Content-Type': 'application/json' };

export const options = {
  scenarios: { transfers: { executor: 'constant-vus', vus: 50, duration: '20s' } },
  setupTimeout: '120s',
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
  // The second line makes k6 report the transfers apart from the setup requests.
  thresholds: { checks: ['rate==1'], 'http_req_duration{name:transfer}': ['max>=0'] },
};

export function setup() {
  const login = JSON.stringify({ username: `load-${Date.now()}`, password: 'load test password' });
  http.post(`${TARGET}/api/users`, login, { headers: json });
  const token = http.post(`${TARGET}/api/tokens`, login, { headers: json }).json('token');
  const headers = { ...json, Authorization: `Bearer ${token}` };
  const accounts = [];
  for (let i = 0; i < ACCOUNTS; i++) {
    const id = http.post(`${TARGET}/api/accounts`, '{"name": "Load"}', { headers }).json('id');
    http.post(`${TARGET}/api/accounts/${id}/deposits`, '{"amountPaise": 100000}', { headers: { ...headers, 'Idempotency-Key': `start-${i}` } });
    accounts.push(id);
  }
  return { headers, accounts };
}

export default function ({ headers, accounts }) {
  const from = Math.floor(Math.random() * accounts.length);
  const to = (from + 1 + Math.floor(Math.random() * (accounts.length - 1))) % accounts.length;
  const body = JSON.stringify({ toAccount: accounts[to], amountPaise: 1 + Math.floor(Math.random() * 500) });
  const params = {
    headers: { ...headers, 'Idempotency-Key': `${__VU}-${__ITER}` },
    responseCallback: http.expectedStatuses(201, 422),   // 422: not enough money, a correct answer
    tags: { name: 'transfer' },
  };
  const first = http.post(`${TARGET}/api/accounts/${accounts[from]}/transfers`, body, params);
  check(first, { 'moved or refused': (r) => r.status === 201 || r.status === 422 });
  if (first.status === 201 && Math.random() < 0.1) {
    const second = http.post(`${TARGET}/api/accounts/${accounts[from]}/transfers`, body, params);
    check(second, { 'repeat gets the same receipt': (r) => r.json('transactionId') === first.json('transactionId') && r.json('repeated') });
  }
}

export function handleSummary({ metrics, setup_data }) {
  const time = metrics['http_req_duration{name:transfer}'].values;
  const ms = (name) => time[name].toFixed(1);
  return {
    stdout: `RESULT accounts=${setup_data.accounts.length} per_second=${(metrics.iterations.values.count / 20).toFixed(0)} `
      + `median=${ms('med')}ms p95=${ms('p(95)')}ms p99=${ms('p(99)')}ms max=${ms('max')}ms `
      + `transfers=${metrics.iterations.values.count} checks_failed=${metrics.checks.values.fails}\n`,
  };
}
