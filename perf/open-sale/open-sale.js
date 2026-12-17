// 판매 오픈 부하. 두 모드가 있다.
//
//   MODE=flow  1만 명이 오픈 순간에 한꺼번에 진입한다. 대기열 진입 → 폴링 → 입장 → 앞열 쏠림 점유 →
//              주문 → 결제 → 확정 확인까지 사용자 한 명이 한 VU로 끝까지 간다. 입장 토큰은 queue가 발급한 것을 쓴다.
//   MODE=nfr7  예매 API 응답 시간을 대기열 폴링 유무로 비교한다(NFR-7). setup에서 예매 사용자 전원을 대기열로 입장시킨 뒤, 예매를 일정한 도착률(BOOK_RATE)로 건다. POLLERS명이 대기열에 들어가 폴링한다. 0이면 폴링 없음.
//              회차의 maxActiveUsers가 예매 사용자 수와 같아야 폴링 사용자가 입장하지 않고 대기열에 남는다(run.sh가 맞춘다).
//
// 모든 요청은 gateway를 거친다. access token은 gateway와 같은 키로 HS256 서명해 만든다
// (gateway가 서명·만료·sub만 보고 사용자 존재 여부는 보지 않는다). 입장 토큰은 queue가 발급한 것을 쓴다.
//
// 환경변수
//   BASE_URL        gateway 주소 (기본 http://gateway:8080)
//   SESSION_ID      회차 ID
//   OPEN_AT_MS      판매 오픈 시각(epoch ms). VU가 이때까지 기다린 뒤 진입한다
//   ACCESS_SECRET   access token 서명 키(.env의 JWT_ACCESS_SECRET)
//   SEAT_BASE       첫 좌석 ID. 좌석은 100열 x 100석, 좌석 ID = SEAT_BASE + 열 * 100 + 번호 - 1 (좌석 템플릿 PERF10K@1)
//   [flow]  USERS(10000)  SPREAD_MS(1000, 진입 시각 분산)  THINK_MS(1500)  MAX_HOLD_ATTEMPTS(10)  MAX_WAIT_S(900)  PAY(1)
//   [nfr7]  BOOK_RATE(50)  DURATION(60s, 초 단위만)  POLLERS(0)  PAY(0)
import http from 'k6/http';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Trend, Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://gateway:8080';
const SID = Number(__ENV.SESSION_ID || 1);
const OPEN_AT_MS = Number(__ENV.OPEN_AT_MS || 0);
const ACCESS_SECRET = __ENV.ACCESS_SECRET;
const SEAT_BASE = Number(__ENV.SEAT_BASE || 1);
const MODE = __ENV.MODE || 'flow';
const USERS = Number(__ENV.USERS || 10000);
const SPREAD_MS = Number(__ENV.SPREAD_MS || 1000);
const THINK_MS = Number(__ENV.THINK_MS || 1500);
const MAX_HOLD_ATTEMPTS = Number(__ENV.MAX_HOLD_ATTEMPTS || 10);
const MAX_WAIT_S = Number(__ENV.MAX_WAIT_S || 900);
const ENTRY_ONLY = __ENV.ENTRY_ONLY === '1'; // 진입만 하고 끝낸다(진입 급증만 따로 본다)
// 1이면 gateway를 거치지 않고 queue에 바로 보낸다(gateway 구간 비용 분리). 인증은 X-User-Id로 대신한다
const DIRECT_QUEUE = __ENV.DIRECT_QUEUE === '1';
const QUEUE_URL = __ENV.QUEUE_URL || 'http://queue:8083';
// 매진(SOLD_OUT) 응답을 이만큼 받으면 대기를 포기하고 떠난다
const SOLD_OUT_LEAVE_AFTER = Number(__ENV.SOLD_OUT_LEAVE_AFTER || 3);
const PAY = (__ENV.PAY || (MODE === 'flow' ? '1' : '0')) === '1';
const BOOK_RATE = Number(__ENV.BOOK_RATE || 50);
const DURATION = __ENV.DURATION || '60s';
const POLLERS = Number(__ENV.POLLERS || 0);
// nfr7의 사용자 ID 구간: 예매 100001~, 폴링 200001~ (flow의 1만 명과 겹치지 않는다)
const BOOK_USER_BASE = 100000;
const POLLER_USER_BASE = 200000;
const ROWS = 100;
const SEATS_PER_ROW = 100;

if (!ACCESS_SECRET) {
  throw new Error('ACCESS_SECRET이 필요하다');
}
// 예매 사용자 수. 도착률 시나리오의 반복 수에 1초분 여유를 더한다. run.sh의 BOOKERS와 같은 식이다
const BOOKERS = BOOK_RATE * (parseInt(DURATION, 10) + 1);

// 단계별 응답 시간. http_req_duration{name:...}와 같지만 summary에서 바로 읽으려고 따로 둔다
const T = {
  enter: new Trend('t_queue_enter', true),
  reenter: new Trend('t_queue_reenter', true),
  poll: new Trend('t_queue_poll', true),
  status: new Trend('t_seat_status', true),
  hold: new Trend('t_hold', true),
  order: new Trend('t_order', true),
  pay: new Trend('t_payment_start', true),
  orderGet: new Trend('t_order_get', true),
};
const wait = new Trend('queue_wait_ms', true); // 진입 요청 완료부터 입장까지
const confirmTime = new Trend('confirm_ms', true); // 결제 시작부터 CONFIRMED까지
const startLag = new Trend('start_lag_ms'); // VU가 오픈 시각보다 얼마나 늦게 시작했나(부하 생성기 지연 확인)
const enterError = new Rate('enter_error');
const C = {
  enterOk: new Counter('enter_ok'),
  enterFail: new Counter('enter_fail'),
  pollCount: new Counter('poll_count'),
  admitted: new Counter('admitted'),
  waitTimeout: new Counter('wait_timeout'),
  pollFail: new Counter('poll_fail'),
  soldOutSeen: new Counter('sold_out_seen'),
  soldOutLeft: new Counter('sold_out_left'),
  soldOutRejected: new Counter('sold_out_rejected'),
  expired: new Counter('expired_reenter'),
  holdOk: new Counter('hold_ok'),
  holdSeats: new Counter('hold_seats'),
  holdConflict: new Counter('hold_conflict'),
  holdLimit: new Counter('hold_limit'),
  holdError: new Counter('hold_error'),
  gaveUp: new Counter('gave_up_no_seat'),
  orderOk: new Counter('order_ok'),
  orderFail: new Counter('order_fail'),
  payOk: new Counter('payment_started'),
  payFail: new Counter('payment_start_fail'),
  confirmed: new Counter('order_confirmed'),
  failedFinal: new Counter('order_failed_final'),
  confirmTimeout: new Counter('order_confirm_timeout'),
  throttled: new Counter('http_429'),
  unavailable: new Counter('http_503'),
  seatsConfirmed: new Counter('seats_confirmed'),
};

export const options = (() => {
  const base = {
    summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
    discardResponseBodies: false,
    // 응답 본문을 읽는 호출만 본문을 받는다. 상태 확인용은 아래에서 따로 끄지 않는다(단순하게 유지)
  };
  if (MODE === 'nfr7') {
    const scenarios = {
      book: {
        executor: 'constant-arrival-rate',
        rate: BOOK_RATE,
        timeUnit: '1s',
        duration: DURATION,
        // setup(오픈 대기와 입장)이 끝나고 15초 뒤부터. 그 사이 폴링이 자리를 잡는다(폴링이 없는 실행도 같게 둔다)
        startTime: '15s',
        preAllocatedVUs: 200,
        maxVUs: 2000,
        exec: 'book',
      },
    };
    if (POLLERS > 0) {
      scenarios.poll = {
        executor: 'constant-vus',
        vus: POLLERS,
        // 폴링은 예매보다 먼저 시작해 안정된 상태에서 겹치게 한다
        duration: `${parseInt(DURATION, 10) + 15}s`,
        exec: 'poller',
      };
    }
    return Object.assign(base, {
      scenarios,
      setupTimeout: `${Math.max(0, Math.ceil((OPEN_AT_MS - Date.now()) / 1000)) + 600}s`,
      // setup의 http.batch로 전원이 admit-stale-after(15초) 안에 다시 폴링하게 동시 요청 수를 늘린다
      batch: 100,
      batchPerHost: 100,
      thresholds: {
        'http_req_duration{name:hold}': ['p(95)<300'],
        'http_req_duration{name:queue_poll}': ['max>=0'],
        'http_req_duration{name:seat_status}': ['max>=0'],
        'http_req_duration{name:order}': ['max>=0'],
        'http_req_duration{name:payment_start}': ['max>=0'],
        'http_req_duration{name:order_get}': ['max>=0'],
      },
    });
  }
  return Object.assign(base, {
    scenarios: {
      flow: {
        executor: 'per-vu-iterations',
        vus: USERS,
        iterations: 1,
        maxDuration: `${MAX_WAIT_S + 120}s`,
        exec: 'flow',
      },
    },
    thresholds: {
      'http_req_duration{name:queue_enter}': ['p(95)<200'],
      enter_error: ['rate<0.01'], // 매진 거절(SESSION_SOLD_OUT)이 아닌 진입 실패
      'http_req_duration{name:hold}': ['p(95)<300'],
      'http_req_duration{name:queue_poll}': ['max>=0'],
      'http_req_duration{name:seat_status}': ['max>=0'],
      'http_req_duration{name:order}': ['max>=0'],
      'http_req_duration{name:payment_start}': ['max>=0'],
      'http_req_duration{name:order_get}': ['max>=0'],
    },
  });
})();

// ---------- 토큰

function b64url(s) {
  return encoding.b64encode(s, 'rawurl');
}

function jwt(secret, claims) {
  const head = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify(claims));
  const sig = crypto.hmac('sha256', secret, `${head}.${body}`, 'base64rawurl');
  return `${head}.${body}.${sig}`;
}

function accessToken(userId) {
  const now = Math.floor(Date.now() / 1000);
  return jwt(ACCESS_SECRET, { sub: String(userId), role: 'USER', jti: `perf-${userId}`, iat: now, exp: now + 3600 });
}

function uuid() {
  const h = '0123456789abcdef';
  let s = '';
  for (let i = 0; i < 36; i++) {
    if (i === 8 || i === 13 || i === 18 || i === 23) s += '-';
    else if (i === 14) s += '4';
    else if (i === 19) s += h[8 + Math.floor(Math.random() * 4)];
    else s += h[Math.floor(Math.random() * 16)];
  }
  return s;
}

// ---------- 요청 도우미

let directUser = 0;
const JSON_HEADERS = { 'Content-Type': 'application/json' };

function call(method, path, body, headers, name, expected, trend) {
  const params = {
    headers: Object.assign({}, JSON_HEADERS, headers),
    tags: { name },
    responseCallback: http.expectedStatuses(...expected),
  };
  let base = BASE_URL;
  if (DIRECT_QUEUE && path.startsWith('/api/v1/queue/')) {
    base = QUEUE_URL;
    params.headers = Object.assign({}, params.headers, { 'X-User-Id': String(directUser) });
  }
  const res = method === 'GET' ? http.get(`${base}${path}`, params) : http.post(`${base}${path}`, body === null ? null : JSON.stringify(body), params);
  if (trend) trend.add(res.timings.duration);
  if (res.status === 429) C.throttled.add(1);
  if (res.status === 503) C.unavailable.add(1);
  return res;
}

function json(res) {
  try {
    return res.json();
  } catch (e) {
    return {};
  }
}

function think(ms) {
  sleep((ms * (0.5 + Math.random())) / 1000);
}

// ---------- 좌석 선택

function pickRow() {
  return Math.floor(ROWS * Math.pow(Math.random(), 3));
}

function pickCount() {
  const roll = Math.random();
  return roll < 0.3 ? 1 : roll < 0.7 ? 2 : roll < 0.8 ? 3 : 4;
}

function seatId(row, number) {
  return SEAT_BASE + row * SEATS_PER_ROW + number;
}

// 첫 시도: 화면을 보기 전 감으로 고른다(상태를 모른다). 앞열에 몰린다.
function pickBlind() {
  const row = pickRow();
  const count = pickCount();
  const first = Math.floor(Math.random() * (SEATS_PER_ROW - count + 1));
  const ids = [];
  for (let i = 0; i < count; i++) ids.push(seatId(row, first + i));
  return ids;
}

// 재시도: 좌석 상태를 보고 앞열부터 연속으로 비어 있는 곳을 찾는다.
function pickFree(status) {
  const taken = new Set([].concat(status.held || [], status.sold || []));
  const count = pickCount();
  const start = pickRow();
  for (let d = 0; d < ROWS; d++) {
    const row = (start + d) % ROWS;
    let run = 0;
    for (let n = 0; n < SEATS_PER_ROW; n++) {
      if (taken.has(seatId(row, n))) {
        run = 0;
      } else if (++run === count) {
        const ids = [];
        for (let i = count - 1; i >= 0; i--) ids.push(seatId(row, n - i));
        return ids;
      }
    }
  }
  return null;
}

// ---------- 예매 단계

function hold(auth, token, seatIds) {
  const res = call(
    'POST',
    `/api/v1/sessions/${SID}/holds`,
    { seatIds },
    Object.assign({ 'X-Entry-Token': token }, auth),
    'hold',
    [201, 409],
    T.hold,
  );
  if (res.status === 201) {
    C.holdOk.add(1);
    C.holdSeats.add(seatIds.length);
    return { holdId: json(res).holdId, seats: seatIds.length };
  }
  if (res.status === 409) {
    if (json(res).code === 'PURCHASE_LIMIT_EXCEEDED') C.holdLimit.add(1);
    else C.holdConflict.add(1);
  } else {
    C.holdError.add(1);
  }
  return null;
}

function order(auth, token, holdId) {
  const res = call('POST', '/api/v1/orders', { holdId }, Object.assign({ 'X-Entry-Token': token, 'Idempotency-Key': uuid() }, auth), 'order', [201], T.order);
  if (res.status !== 201) {
    C.orderFail.add(1);
    return null;
  }
  C.orderOk.add(1);
  return json(res).orderId;
}

function startPayment(auth, token, orderId) {
  const res = call(
    'POST',
    `/api/v1/orders/${orderId}/payment`,
    { method: 'CARD', cardToken: 'tok_approve' },
    Object.assign({ 'X-Entry-Token': token, 'Idempotency-Key': uuid() }, auth),
    'payment_start',
    [202],
    T.pay,
  );
  if (res.status !== 202) {
    C.payFail.add(1);
    return false;
  }
  C.payOk.add(1);
  return true;
}

function awaitConfirm(auth, orderId, seats) {
  const t0 = Date.now();
  for (let i = 0; i < 30; i++) {
    sleep(0.5 + Math.random() * 0.5);
    const res = call('GET', `/api/v1/orders/${orderId}`, null, auth, 'order_get', [200], T.orderGet);
    const status = json(res).status;
    if (status === 'CONFIRMED') {
      C.confirmed.add(1);
      C.seatsConfirmed.add(seats);
      confirmTime.add(Date.now() - t0);
      return;
    }
    if (status === 'FAILED' || status === 'EXPIRED' || status === 'REFUNDED' || status === 'REFUNDING' || status === 'REFUND_FAILED') {
      C.failedFinal.add(1);
      return;
    }
  }
  C.confirmTimeout.add(1);
}

// 매진 중 새 진입은 409 SESSION_SOLD_OUT이 정상 응답이다(QUE-8)
function soldOutRejected(res) {
  if (res.status !== 409 || json(res).code !== 'SESSION_SOLD_OUT') return false;
  C.soldOutRejected.add(1);
  return true;
}

// ---------- flow

export function flow() {
  const userId = exec.vu.idInTest; // 1부터
  directUser = userId;
  const auth = { Authorization: `Bearer ${accessToken(userId)}` };

  const lag = Date.now() - OPEN_AT_MS;
  if (lag < 0) sleep(-lag / 1000);
  else startLag.add(lag);
  sleep((Math.random() * SPREAD_MS) / 1000);

  // 1. 진입
  let enteredAt = 0;
  let body = null;
  for (let attempt = 0; attempt < 5; attempt++) {
    const res = call('POST', `/api/v1/queue/sessions/${SID}/entries`, null, auth, 'queue_enter', [200, 201, 409], T.enter);
    const rejected = soldOutRejected(res);
    enterError.add(!rejected && res.status !== 200 && res.status !== 201);
    if (rejected) return;
    if (res.status === 200 || res.status === 201) {
      C.enterOk.add(1);
      enteredAt = Date.now();
      body = json(res);
      break;
    }
    C.enterFail.add(1);
    sleep(1 + Math.random());
  }
  if (!body || ENTRY_ONLY) return;

  // 2. 대기열 폴링
  const deadline = Date.now() + MAX_WAIT_S * 1000;
  let soldOutCount = 0;
  while (body.status !== 'ADMITTED') {
    if (Date.now() > deadline) {
      C.waitTimeout.add(1);
      return;
    }
    if (body.status === 'EXPIRED') {
      C.expired.add(1);
      // 재진입은 부하가 가라앉은 뒤라 첫 진입 p95에 섞지 않는다
      const res = call('POST', `/api/v1/queue/sessions/${SID}/entries`, null, auth, 'queue_reenter', [200, 201, 409], T.reenter);
      if (soldOutRejected(res)) return;
      body = json(res);
      continue;
    }
    if (body.status === 'SOLD_OUT') {
      // 매진 안내를 몇 번 보면 사용자는 떠난다(대기 포기)
      C.soldOutSeen.add(1);
      soldOutCount++;
      if (soldOutCount >= SOLD_OUT_LEAVE_AFTER) {
        http.del(`${BASE_URL}/api/v1/queue/sessions/${SID}/entries/me`, null, { headers: auth, tags: { name: 'queue_leave' }, responseCallback: http.expectedStatuses(204) });
        C.soldOutLeft.add(1);
        return;
      }
    }
    sleep((body.pollAfterMs || 3000) / 1000);
    const res = call('GET', `/api/v1/queue/sessions/${SID}/entries/me`, null, auth, 'queue_poll', [200], T.poll);
    C.pollCount.add(1);
    if (res.status !== 200) C.pollFail.add(1);
    body = res.status === 200 ? json(res) : { status: 'WAITING', pollAfterMs: 3000 };
  }
  C.admitted.add(1);
  wait.add(Date.now() - enteredAt);
  const token = body.entryToken;

  // 3. 좌석 화면: 상태를 한 번 보고 고른다
  think(THINK_MS);
  let status = json(call('GET', `/api/v1/sessions/${SID}/seat-status`, null, auth, 'seat_status', [200], T.status));
  let held = null;
  for (let attempt = 0; attempt < MAX_HOLD_ATTEMPTS && !held; attempt++) {
    // 첫 시도는 화면을 보기 전에 마음먹은 좌석을 누른다. 실패하면 새 상태를 보고 다시 고른다
    const ids = attempt === 0 ? pickBlind() : pickFree(status);
    if (!ids) break;
    held = hold(auth, token, ids);
    if (!held) {
      think(THINK_MS / 2);
      status = json(call('GET', `/api/v1/sessions/${SID}/seat-status`, null, auth, 'seat_status', [200], T.status));
    }
  }
  if (!held) {
    C.gaveUp.add(1);
    return;
  }

  // 4. 주문, 결제
  think(THINK_MS);
  const orderId = order(auth, token, held.holdId);
  if (!orderId || !PAY) return;
  think(THINK_MS);
  if (startPayment(auth, token, orderId)) awaitConfirm(auth, orderId, held.seats);
}

// ---------- nfr7

// 예매 사용자 전원을 대기열로 입장시킨다. 토큰은 모아서 넘기지 않는다(k6는 setup 반환값을 폴링 VU까지 VU마다 복사한다).
// 요약의 run=과 초당 요청 수에는 여기서 쓴 오픈 대기·입장 시간이 섞인다(단계별 응답 시간에는 안 섞인다)
export function setup() {
  if (MODE !== 'nfr7') return null;
  sleep(Math.max(0, OPEN_AT_MS - Date.now()) / 1000 + 1);
  const path = `${BASE_URL}/api/v1/queue/sessions/${SID}/entries`;
  const request = (method, url, i, name, expected) => [
    method,
    url,
    null,
    {
      headers: { Authorization: `Bearer ${accessToken(BOOK_USER_BASE + i + 1)}` },
      tags: { name },
      responseCallback: http.expectedStatuses(...expected),
    },
  ];
  // 진입이 실패한 사용자는 다음 차례에 다시 진입한다
  let toEnter = [...Array(BOOKERS).keys()];
  let toPoll = [];
  const deadline = Date.now() + 480 * 1000;
  while (toEnter.length + toPoll.length > 0) {
    if (Date.now() > deadline) {
      throw new Error(`입장 토큰을 받지 못한 예매 사용자 ${toEnter.length + toPoll.length}/${BOOKERS}`);
    }
    const users = toEnter.concat(toPoll);
    const entering = toEnter.length;
    const responses = http.batch(
      users.map((i, k) =>
        k < entering
          ? request('POST', path, i, 'queue_enter_setup', [200, 201])
          : request('GET', `${path}/me`, i, 'queue_poll_setup', [200]),
      ),
    );
    toEnter = [];
    toPoll = [];
    responses.forEach((res, k) => {
      const i = users[k];
      const body = res.status === 200 || res.status === 201 ? json(res) : {};
      if (body.status === 'ADMITTED') return;
      if (body.status === 'WAITING') toPoll.push(i);
      else if (k < entering || body.status === 'EXPIRED') toEnter.push(i);
      else toPoll.push(i);
    });
    sleep(2);
  }
  return null;
}

// 예매 하나: 점유(좌석 2개) → 주문 → (PAY=1이면 결제 시작). 좌석과 사용자는 반복 번호로 정해 서로 겹치지 않는다.
export function book() {
  const n = exec.scenario.iterationInTest; // 0부터
  const userId = BOOK_USER_BASE + n + 1;
  const auth = { Authorization: `Bearer ${accessToken(userId)}` };
  // 입장한 사용자는 순번 조회로 토큰을 다시 받는다. 폴링 측정(queue_poll)에 섞이지 않게 이름을 나눈다
  const token = json(call('GET', `/api/v1/queue/sessions/${SID}/entries/me`, null, auth, 'queue_token', [200], null)).entryToken;
  const first = (n * 2) % (ROWS * SEATS_PER_ROW);
  const held = hold(auth, token, [SEAT_BASE + first, SEAT_BASE + first + 1]);
  if (!held) return;
  const orderId = order(auth, token, held.holdId);
  if (orderId && PAY) startPayment(auth, token, orderId);
}

// 대기열에 들어가 폴링만 하는 사용자. 폴링 주기는 서버가 알려 준다(pollAfterMs)
export function poller() {
  const userId = POLLER_USER_BASE + exec.vu.idInTest;
  const auth = { Authorization: `Bearer ${accessToken(userId)}` };
  if (exec.vu.iterationInInstance === 0) {
    const untilOpen = OPEN_AT_MS - Date.now();
    sleep(Math.max(0, untilOpen) / 1000 + Math.random() * 3);
    soldOutRejected(call('POST', `/api/v1/queue/sessions/${SID}/entries`, null, auth, 'queue_enter_poller', [200, 201, 409], null));
  }
  const res = call('GET', `/api/v1/queue/sessions/${SID}/entries/me`, null, auth, 'queue_poll', [200], T.poll);
  C.pollCount.add(1);
  const after = res.status === 200 ? json(res).pollAfterMs : 3000;
  sleep(((after || 3000) * (0.9 + Math.random() * 0.2)) / 1000);
}

// ---------- 요약

export function handleSummary(data) {
  return { '/out/summary.json': JSON.stringify(data, null, 2), stdout: textSummary(data) };
}

function textSummary(data) {
  const m = data.metrics;
  const t = (name) => {
    const v = m[name] && m[name].values;
    return v && v.med !== undefined ? `p50=${v.med.toFixed(1)} p95=${v['p(95)'].toFixed(1)} p99=${v['p(99)'].toFixed(1)} max=${v.max.toFixed(1)}` : '-';
  };
  const c = (name) => (m[name] ? m[name].values.count : 0);
  const d = (name) => {
    const v = m[name] && m[name].values;
    return v && v.med !== undefined ? v : null;
  };
  const sub = (name) => {
    const v = d(`http_req_duration{name:${name}}`);
    return v ? `p50=${v.med.toFixed(1)} p95=${v['p(95)'].toFixed(1)} p99=${v['p(99)'].toFixed(1)} max=${v.max.toFixed(1)}` : '-';
  };
  const secs = data.state.testRunDurationMs / 1000;
  const lines = [
    `mode=${MODE} users=${USERS} run=${secs.toFixed(0)}s requests=${c('http_reqs')} (${(c('http_reqs') / secs).toFixed(0)}/s) 429=${c('http_429')} 503=${c('http_503')}`,
    `http_req_failed ${m.http_req_failed ? (m.http_req_failed.values.rate * 100).toFixed(2) : '-'}%  dropped_iterations=${c('dropped_iterations')}`,
    '--- 응답 시간 (ms), 단계별',
  ];
  for (const name of ['queue_enter', 'queue_poll', 'seat_status', 'hold', 'order', 'payment_start', 'order_get']) {
    lines.push(`${name.padEnd(14)} ${sub(name)}`);
  }
  lines.push(
    '--- 진입',
    `enter_ok=${c('enter_ok')} enter_fail=${c('enter_fail')} polls=${c('poll_count')} admitted=${c('admitted')} expired_reenter=${c('expired_reenter')} sold_out_seen=${c('sold_out_seen')} sold_out_left=${c('sold_out_left')} sold_out_rejected=${c('sold_out_rejected')} wait_timeout=${c('wait_timeout')} poll_fail=${c('poll_fail')}`,
    `queue_wait_ms  ${t('queue_wait_ms')}`,
    `start_lag_ms   ${t('start_lag_ms')}`,
    '--- 예매',
    `hold_ok=${c('hold_ok')} (seats ${c('hold_seats')}) conflict=${c('hold_conflict')} limit=${c('hold_limit')} error=${c('hold_error')} gave_up=${c('gave_up_no_seat')}`,
    `order_ok=${c('order_ok')} fail=${c('order_fail')} payment_started=${c('payment_started')} fail=${c('payment_start_fail')}`,
    `confirmed=${c('order_confirmed')} (seats ${c('seats_confirmed')}) failed_final=${c('order_failed_final')} confirm_timeout=${c('order_confirm_timeout')}`,
    `confirm_ms     ${t('confirm_ms')}`,
    '',
  );
  return lines.join('\n');
}
