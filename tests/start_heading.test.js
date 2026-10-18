/*
 * 경로 요청의 출발 방향 — TMAP angle · directionOption · speed
 * 실행: node --test tests/*.test.js
 *
 * 노리는 것
 *   구간이 넘어갈 때 TMAP이 출발점을 반대 차로에 붙여 역방향 출발·유턴 경로를 내지 않도록,
 *   이전 구간 경로 끝의 진행 방향을 새 구간 요청에 싣는다.
 *   방향이 불확실하면(최초 출발·이탈·차가 반대로 달림) 아예 싣지 않는다.
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.join(__dirname, '..');
const HTML = fs.readFileSync(path.join(ROOT, 'index.html'), 'utf8');

function extractFunction(name){
  const m = HTML.match(new RegExp('(async\\s+)?function ' + name + '\\s*\\('));
  assert.ok(m, name + ' 함수를 찾지 못했습니다');
  const start = m.index;
  let depth = 0;
  for (let i = HTML.indexOf('{', start); i < HTML.length; i++){
    if (HTML[i] === '{') depth++;
    else if (HTML[i] === '}' && --depth === 0) return HTML.slice(start, i + 1);
  }
  throw new Error(name + ' 함수의 끝을 찾지 못했습니다');
}
function extractConst(name){
  const m = HTML.match(new RegExp('const ' + name + '\\s*=\\s*([^;]+);'));
  assert.ok(m, name + ' 상수를 찾지 못했습니다');
  return 'const ' + name + ' = ' + m[1] + ';';
}

const FUNCS = ['haversine', 'bearing', 'bearingDiff', 'normalizeAngle', 'routeArrivalBearing',
  'currentSpeedKmh', 'reliableCarHeading', 'routeEndHeadingFor', 'routeEndKinked', 'legTransitionStart',
  'applyStartParams', 'fetchTmapRoute', 'nextLeg'];
const CONSTS = ['START_HEADING_TAIL_M', 'START_HEADING_DISTINCT_M', 'START_HEADING_JOIN_M',
  'START_HEADING_CONFLICT_DEG', 'START_HEADING_KINK_DEG', 'START_HEADING_MIN_SPEED_MS', 'START_HEADING_MAX_ACC_M',
  'START_FIX_MAX_AGE_MS', 'OFF_ROUTE_REQUIRED_COUNT', 'TMAP_MAX_PASS_POINTS'];

/* 북쪽으로 곧게 뻗은 길: 위도 0.0001° ≈ 11.1 m */
const N = (i) => [37.5000 + i * 0.0001, 127.0000];
const E = (i) => [37.5000, 127.0000 + i * 0.000113];   // 동쪽 ≈ 10 m 간격

/** 출발 방향 함수와 fetchTmapRoute·nextLeg 만 가짜 환경에서 돌린다 */
function makeApp(){
  const requests = [];   // fetch 로 나간 요청 { body: URLSearchParams, resolve }
  const applied = [];    // parseTmapRoute 로 실제 반영된 응답의 구간 id
  const applyLegCalls = [];
  const src = `
    // 브라우저에서 연 경우와 같게 — Android 앱 연결(NavApp)이 없다
    const APP_MODE = false; let appEchoOff = false; function appPost(){} function appPostSelection(){} function appSave(){} function textToBase64(){ return ''; }
    ${CONSTS.map(extractConst).join('\n')}
    const TMAP = { routes: 'https://example.invalid/routes' };
    let appKey = 'k', editMode = false, isPlaying = false, sdkReady = true;
    let legs = [], legIdx = 0;
    let routeCoords = [], routeSteps = [], activeRouteLegId = null;
    let routeIsFallback = false, routeEndJoined = false;
    let routeAbort = null, routeRequestSeq = 0, curStepIdx = 0, announced = {};
    let lastPos = null, lastAccuracy = null, lastFixAt = 0, lastSpeedMs = null, lastCourseDeg = null;
    let offRouteCount = 0, followMode = false, legStartTime = null, legStartPos = null;
    const map = null, FIXED_ROUTES = {}, WAYPOINTS = {};
    const doneSet = new Set();
    function applyFixedRoute(){ return false; }
    function routeFor(id){ return FIXED_ROUTES[id]; }   // 확정 경로 없음
    function showSpin(){}
    function clearRoute(){ routeCoords = []; activeRouteLegId = null; routeIsFallback = false; routeEndJoined = false; }
    function sanitizeWaypoints(s, e, l){ return l.slice(); }
    function plannedMetersFor(){ return 0; }
    function trimWaypoints(l){ return l; }
    function toast(){} function speak(){} function renderControls(){} function saveCheckpoint(){}
    function parseTmapRoute(f){ routeCoords = f[0].coords; __applied.push(f[0].leg); }
    function drawRouteLines(){} function applyRouteProgressCheckpoint(){} function placeEndpointMarkers(){}
    function renderStepsList(){} function updateStats(){} function showTurn(){} function fitRoute(){}
    function refreshGuidance(){} function fallbackRoute(){ routeCoords = []; }
    function LL(){ return {}; }
    function applyLeg(start){ __applyLegCalls.push({ legIdx, start }); }
    function fetch(url, opt){
      return new Promise(resolve => __requests.push({ body: new URLSearchParams(opt.body), resolve }));
    }
    ${FUNCS.map(extractFunction).join('\n')}
    this.api = {
      normalizeAngle, routeArrivalBearing, currentSpeedKmh, reliableCarHeading,
      routeEndHeadingFor, legTransitionStart, applyStartParams, fetchTmapRoute, nextLeg,
      set(o){
        if ('legs' in o) legs = o.legs;
        if ('legIdx' in o) legIdx = o.legIdx;
        if ('routeCoords' in o) routeCoords = o.routeCoords;
        if ('activeRouteLegId' in o) activeRouteLegId = o.activeRouteLegId;
        if ('routeIsFallback' in o) routeIsFallback = o.routeIsFallback;
        if ('routeEndJoined' in o) routeEndJoined = o.routeEndJoined;
        if ('lastSpeedMs' in o) lastSpeedMs = o.lastSpeedMs;
        if ('lastCourseDeg' in o) lastCourseDeg = o.lastCourseDeg;
        if ('lastAccuracy' in o) lastAccuracy = o.lastAccuracy;
        if ('fixAgeMs' in o) lastFixAt = Date.now() - o.fixAgeMs;
        if ('offRouteCount' in o) offRouteCount = o.offRouteCount;
        if ('editMode' in o) editMode = o.editMode;
      },
      get activeRouteLegId(){ return activeRouteLegId; },
    };
  `;
  const ctx = {
    __requests: requests, __applied: applied, __applyLegCalls: applyLegCalls,
    Math, Number, Array, isFinite, String, Object, Promise, Date, Set, URLSearchParams,
    AbortController, console: { warn(){} },
  };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return Object.assign(ctx.api, { requests, applied, applyLegCalls });
}

/** 구간 A(북쪽으로 달려 도착) → 구간 B(A 도착점에서 출발) */
function twoLegs(){
  const aCoords = [0, 1, 2, 3, 4, 5].map(N);
  const end = aCoords[aCoords.length - 1];
  return {
    aCoords,
    legs: [
      { id: 'A', sLL: aCoords[0], eLL: end },
      { id: 'B', sLL: end.slice(), eLL: [end[0], end[1] + 0.01] },
    ],
  };
}
function drivingApp(extra){
  const app = makeApp();
  const { aCoords, legs } = twoLegs();
  app.set(Object.assign({ legs, legIdx: 0, routeCoords: aCoords, activeRouteLegId: 'A',
                          lastSpeedMs: 12, lastCourseDeg: 2, lastAccuracy: 8, fixAgeMs: 500 }, extra || {}));
  return { app, legs };
}
const near = (a, b, tol) => Math.abs(((a - b + 540) % 360) - 180) <= (tol || 1);

/* ── 각도 정규화 ── */

test('359.8° 는 360 이 아니라 0 으로 정규화된다', () => {
  const app = makeApp();
  assert.strictEqual(app.normalizeAngle(359.8), 0);
  assert.strictEqual(app.normalizeAngle(359.4), 359);
  assert.strictEqual(app.normalizeAngle(360), 0);
  assert.strictEqual(app.normalizeAngle(-10), 350);
  assert.strictEqual(app.normalizeAngle(-0.3), 0);
  assert.strictEqual(app.normalizeAngle(721.2), 1);
  assert.strictEqual(app.normalizeAngle(89.5), 90);
});

test('숫자가 아닌 각도는 null', () => {
  const app = makeApp();
  [null, undefined, '', NaN, Infinity, 'abc'].forEach(v => assert.strictEqual(app.normalizeAngle(v), null));
});

/* ── 경로 끝 도착 방향 ── */

test('북쪽 직선 경로의 도착 방향은 0°, 동쪽은 90° — 좌표는 [lat, lng] 순서', () => {
  const app = makeApp();
  assert.ok(near(app.routeArrivalBearing([0, 1, 2, 3].map(N)), 0));
  assert.ok(near(app.routeArrivalBearing([0, 1, 2, 3].map(E)), 90));
  // 거꾸로 달리면 남쪽(180°)
  assert.ok(near(app.routeArrivalBearing([3, 2, 1, 0].map(N)), 180));
});

test('끝에 중복 좌표·1m 조각이 붙어도 방향이 튀지 않는다', () => {
  const app = makeApp();
  const end = N(5);
  const coords = [0, 1, 2, 3, 4, 5].map(N).concat([end.slice(), end.slice(),
    [end[0] + 0.000001, end[1] + 0.000008]]);   // 1m 미만으로 동쪽에 붙은 점 — 이게 마지막 점
  const b = app.routeArrivalBearing(coords);
  assert.ok(near(b, 0, 5), '도착 방향 ' + b);
});

test('마지막 몇 m 만 동쪽으로 꺾여도 약 20m 구간 기준이라 북쪽 성분이 남는다', () => {
  const app = makeApp();
  // 북쪽 50m 후 동쪽 3m — 마지막 두 점만 쓰면 90°가 나온다
  const end = N(5);
  const coords = [0, 1, 2, 3, 4, 5].map(N).concat([[end[0], end[1] + 0.000034]]);
  const b = app.routeArrivalBearing(coords);
  assert.ok(b < 15 || b > 345, '도착 방향 ' + b);
});

test('짧은 경로는 쓸 수 있는 서로 다른 점으로 대체한다', () => {
  const app = makeApp();
  // 끝점에서 5m 떨어진 점 하나뿐
  const b = app.routeArrivalBearing([[37.5, 127.0], [37.500045, 127.0]]);
  assert.ok(near(b, 0, 2), '도착 방향 ' + b);
});

test('모든 점이 같거나 2m 안이면 방향을 모른다(null)', () => {
  const app = makeApp();
  assert.strictEqual(app.routeArrivalBearing([[37.5, 127], [37.5, 127], [37.5, 127]]), null);
  assert.strictEqual(app.routeArrivalBearing([[37.5, 127], [37.500005, 127]]), null);
  assert.strictEqual(app.routeArrivalBearing([[37.5, 127]]), null);
  assert.strictEqual(app.routeArrivalBearing([]), null);
  assert.strictEqual(app.routeArrivalBearing(null), null);
});

/* ── 속도 ── */

test('속도는 m/s → km/h 정수, 정차는 0, 없거나 오래되면 null — 최소값을 강제하지 않는다', () => {
  const app = makeApp();
  app.set({ lastSpeedMs: 12.5, fixAgeMs: 100 }); assert.strictEqual(app.currentSpeedKmh(), 45);
  app.set({ lastSpeedMs: 1, fixAgeMs: 100 });    assert.strictEqual(app.currentSpeedKmh(), 4);
  app.set({ lastSpeedMs: 0, fixAgeMs: 100 });    assert.strictEqual(app.currentSpeedKmh(), 0);
  app.set({ lastSpeedMs: null, fixAgeMs: 100 }); assert.strictEqual(app.currentSpeedKmh(), null);
  app.set({ lastSpeedMs: NaN, fixAgeMs: 100 });  assert.strictEqual(app.currentSpeedKmh(), null);
  app.set({ lastSpeedMs: -1, fixAgeMs: 100 });   assert.strictEqual(app.currentSpeedKmh(), null);
  app.set({ lastSpeedMs: 10, fixAgeMs: 60000 }); assert.strictEqual(app.currentSpeedKmh(), null);
});

/* ── 요청 body ── */

test('방향이 있으면 angle·directionOption=1·speed 를 싣는다', () => {
  const app = makeApp();
  const body = new URLSearchParams();
  app.applyStartParams(body, { angle: 359.8, speedKmh: 0 });
  assert.strictEqual(body.get('angle'), '0');
  assert.strictEqual(body.get('directionOption'), '1');
  assert.strictEqual(body.get('speed'), '0');
});

test('방향이 없으면 angle·directionOption 을 넣지 않는다 (speed 만 있을 수 있다)', () => {
  const app = makeApp();
  const b1 = new URLSearchParams(); app.applyStartParams(b1, { speedKmh: 30 });
  assert.strictEqual(b1.has('angle'), false);
  assert.strictEqual(b1.has('directionOption'), false);
  assert.strictEqual(b1.get('speed'), '30');
  const b2 = new URLSearchParams(); app.applyStartParams(b2, undefined);
  assert.strictEqual(b2.toString(), '');
  const b3 = new URLSearchParams(); app.applyStartParams(b3, {});
  assert.strictEqual(b3.toString(), '');
});

/* ── 상황별 방향 출처 ── */

test('정상 전환 — 이전 구간 경로 끝 방향을 쓴다', () => {
  const { app, legs } = drivingApp();
  const st = app.legTransitionStart(legs[0], legs[1]);
  assert.ok(near(st.angle, 0, 2), 'angle ' + st.angle);
  assert.strictEqual(st.speedKmh, 43);
});

test('지금 차 방향이 아니라 경로 끝 방향 — 회전 전이라도 출발점 기준 방향이 실린다', () => {
  // 차는 아직 북동쪽(45°)으로 달리는 중이지만 경로 끝은 북쪽 — 120° 안이면 경로 끝을 쓴다
  const { app, legs } = drivingApp({ lastCourseDeg: 45 });
  assert.ok(near(app.legTransitionStart(legs[0], legs[1]).angle, 0, 2));
});

test('정차 중 — 방향은 경로 끝 기준으로 싣고 speed 는 0', () => {
  const { app, legs } = drivingApp({ lastSpeedMs: 0, lastCourseDeg: null });
  const st = app.legTransitionStart(legs[0], legs[1]);
  assert.ok(near(st.angle, 0, 2));
  assert.strictEqual(st.speedKmh, 0);
});

test('속도·기기 방향 정보가 없어도 경로 끝 방향은 쓰고 speed 는 뺀다', () => {
  const { app, legs } = drivingApp({ lastSpeedMs: null, lastCourseDeg: null, fixAgeMs: 999999 });
  const st = app.legTransitionStart(legs[0], legs[1]);
  assert.ok(near(st.angle, 0, 2));
  assert.strictEqual('speedKmh' in st, false);
});

test('최초 출발 — 이전 구간 경로가 없으면 방향을 뺀다', () => {
  const app = makeApp();
  const { legs } = twoLegs();
  app.set({ legs, routeCoords: [], activeRouteLegId: null });
  assert.strictEqual('angle' in app.legTransitionStart(null, legs[0]), false);
  assert.strictEqual('angle' in app.legTransitionStart(legs[0], legs[1]), false);
});

test('그려진 경로가 다른 구간 것이면 방향을 뺀다 (구간 건너뛰기)', () => {
  const { app, legs } = drivingApp({ activeRouteLegId: 'Z' });
  assert.strictEqual('angle' in app.legTransitionStart(legs[0], legs[1]), false);
});

test('이전 경로 끝이 새 구간 출발점과 50m 넘게 떨어지면 방향을 뺀다', () => {
  const { app, legs } = drivingApp();
  legs[1].sLL = [legs[1].sLL[0] + 0.001, legs[1].sLL[1]];   // ≈ 111 m 북쪽
  assert.strictEqual('angle' in app.legTransitionStart(legs[0], legs[1]), false);
});

test('TMAP 실패로 그린 직선 대체 경로는 방향을 믿지 않는다', () => {
  const { app, legs } = drivingApp({ routeIsFallback: true });
  assert.strictEqual('angle' in app.legTransitionStart(legs[0], legs[1]), false);
});

test('경로 이탈이 확정된 상태에서는 방향을 뺀다', () => {
  const { app, legs } = drivingApp({ offRouteCount: 3 });
  assert.strictEqual('angle' in app.legTransitionStart(legs[0], legs[1]), false);
  app.set({ offRouteCount: 1 });   // 한두 번 튄 것은 이탈이 아니다
  assert.ok('angle' in app.legTransitionStart(legs[0], legs[1]));
});

test('차가 경로 끝과 반대로 달리고 있으면(신뢰 가능한 방향) 방향을 뺀다', () => {
  const { app, legs } = drivingApp({ lastCourseDeg: 180 });
  assert.strictEqual('angle' in app.legTransitionStart(legs[0], legs[1]), false);
});

test('반대 방향이라도 느리거나 측위가 나쁘거나 오래된 기기 방향은 무시한다', () => {
  [{ lastSpeedMs: 1 }, { lastAccuracy: 80 }, { fixAgeMs: 60000 }].forEach(o => {
    const { app, legs } = drivingApp(Object.assign({ lastCourseDeg: 180 }, o));
    assert.ok('angle' in app.legTransitionStart(legs[0], legs[1]), JSON.stringify(o));
  });
});

test('도착 핀까지 이어 붙인 마지막 선은 빼고 도로 끝 방향을 쓴다', () => {
  const app = makeApp();
  // 북쪽 도로 끝에서 동쪽 30m 떨어진 핀으로 이어 붙인 경로
  const road = [0, 1, 2, 3, 4, 5].map(N);
  const pin = [road[5][0], road[5][1] + 0.00034];
  const legs = [{ id: 'A', sLL: road[0], eLL: pin }, { id: 'B', sLL: pin.slice(), eLL: [37.6, 127.1] }];
  app.set({ legs, routeCoords: road.concat([pin]), activeRouteLegId: 'A', routeEndJoined: true });
  assert.ok(near(app.routeEndHeadingFor(legs[0], legs[1]), 0, 2));
  // 표시가 없으면(고정경로 등) 90° 꺾인 마지막 선을 보고 방향을 모른다고 본다
  app.set({ routeEndJoined: false });
  assert.strictEqual(app.routeEndHeadingFor(legs[0], legs[1]), null);
});

test('끝이 완만하게 휘는 경로는 꺾임으로 보지 않는다', () => {
  const app = makeApp();
  // 10m 마다 5°씩 오른쪽으로 휘는 길
  const c = [[37.5, 127.0]];
  for (let i = 1; i <= 8; i++){
    const deg = i * 5 * Math.PI / 180, p = c[c.length - 1];
    c.push([p[0] + 0.00009 * Math.cos(deg), p[1] + 0.000113 * Math.sin(deg)]);
  }
  const legs = [{ id: 'A', sLL: c[0], eLL: c[8] }, { id: 'B', sLL: c[8].slice(), eLL: [37.6, 127.1] }];
  app.set({ legs, routeCoords: c, activeRouteLegId: 'A', routeEndJoined: false });
  const b = app.routeEndHeadingFor(legs[0], legs[1]);
  assert.ok(b != null && b > 20 && b < 45, '도착 방향 ' + b);
});

test('routes.json 고정경로 — 끝이 핀 연결선으로 꺾인 경로는 방향을 빼고, 곧은 경로는 쓴다', () => {
  const ROUTES = JSON.parse(fs.readFileSync(path.join(ROOT, 'routes.json'), 'utf8'));
  const app = makeApp();
  let kinked = 0, used = 0;
  Object.entries(ROUTES.fixedRoutes).forEach(([id, f]) => {
    const end = f.coords[f.coords.length - 1];
    const legs = [{ id, sLL: f.coords[0], eLL: end }, { id: id + '-next', sLL: end.slice(), eLL: [0, 0] }];
    app.set({ legs, routeCoords: f.coords, activeRouteLegId: id, routeEndJoined: false });
    const b = app.routeEndHeadingFor(legs[0], legs[1]);
    if (b == null) kinked++; else { used++; assert.ok(b >= 0 && b < 360); }
  });
  assert.ok(kinked > 0 && used > 0, '꺾임 ' + kinked + ' · 사용 ' + used);
});

/* ── 구간 전환 → 요청 ── */

test('nextLeg 는 이전 경로가 지워지기 전에 방향을 구해 applyLeg 로 넘긴다', () => {
  const { app } = drivingApp();
  app.nextLeg();
  assert.strictEqual(app.applyLegCalls.length, 1);
  assert.strictEqual(app.applyLegCalls[0].legIdx, 1);
  assert.ok(near(app.applyLegCalls[0].start.angle, 0, 2));
});

test('fetchTmapRoute 는 받은 출발 정보를 TMAP 요청 body 에 싣는다', () => {
  const { app, legs } = drivingApp();
  app.fetchTmapRoute(legs[1].sLL, legs[1].eLL, 'B', { angle: 359.8, speedKmh: 43 });
  const b = app.requests[0].body;
  assert.strictEqual(b.get('angle'), '0');
  assert.strictEqual(b.get('directionOption'), '1');
  assert.strictEqual(b.get('speed'), '43');
  assert.strictEqual(b.get('startX'), String(legs[1].sLL[1]));   // X = 경도
  assert.strictEqual(b.get('startY'), String(legs[1].sLL[0]));   // Y = 위도
});

test('출발 정보 없이 부르면(최초 출발·구간 선택) angle·directionOption·speed 가 없다', () => {
  const { app, legs } = drivingApp();
  app.fetchTmapRoute(legs[0].sLL, legs[0].eLL, 'A');
  const b = app.requests[0].body;
  ['angle', 'directionOption', 'speed'].forEach(k => assert.strictEqual(b.has(k), false, k));
});

test('편집 중에는 출발 정보를 싣지 않는다', () => {
  const { app, legs } = drivingApp({ editMode: true });
  app.fetchTmapRoute(legs[1].sLL, legs[1].eLL, 'B', { angle: 10, speedKmh: 5 });
  assert.strictEqual(app.requests[0].body.has('angle'), false);
});

test('빠른 구간 전환 — 늦게 도착한 이전 요청 응답은 현재 경로를 덮어쓰지 않는다', async () => {
  const { app, legs } = drivingApp();
  const ok = (leg, coords) => ({ ok: true, json: async () => ({ features: [{ leg, coords }] }) });

  const pB = app.fetchTmapRoute(legs[1].sLL, legs[1].eLL, 'B', { angle: 0 });
  const pC = app.fetchTmapRoute([37.6, 127.1], [37.7, 127.2], 'C', {});
  // C 가 먼저 오고, B 가 나중에 온다
  app.requests[1].resolve(ok('C', [[37.6, 127.1], [37.7, 127.2]]));
  await pC;
  app.requests[0].resolve(ok('B', [[0, 0], [1, 1]]));
  await pB;
  assert.deepStrictEqual(app.applied, ['C']);
  assert.strictEqual(app.activeRouteLegId, 'C');
});

test('실제 앱 호출부 — 미리보기 요청도 같은 출발 정보를 쓰고, 전체 보기는 쓰지 않는다', () => {
  const preview = extractFunction('maybePreviewNextRoute');
  assert.match(preview, /fetchLegCoords\(next,\s*legTransitionStart\(legs\[at\],\s*next\)\)/);
  assert.match(extractFunction('fetchLegCoords'), /applyStartParams\(body, start\)/);
  assert.match(extractFunction('applyLeg'), /fetchTmapRoute\(leg\.sLL, leg\.eLL, leg\.id, start\)/);
  // 전체 보기(구간별 좌표 모으기)는 출발 정보 없이 부른다
  const overviewCalls = HTML.match(/fetchLegCoords\((lg|leg)\)/g) || [];
  assert.ok(overviewCalls.length >= 2, '전체 보기 호출 ' + overviewCalls.length);
});
