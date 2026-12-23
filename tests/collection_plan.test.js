/*
 * 🎯 추천 수집 주행 — Route Viewer 수집 계획(CollectionPlan) → TMAP 경로 → 필수 구간 검증 → 확정 경로 → 주행 결과(DriveResult)
 * 실행: node --test tests/*.test.js
 *
 * index.html 의 실제 함수를 샌드박스에 띄운다. TMAP 은 가짜 fetch 로 흉내 낸다 — 요청한 경유점이 계획 도로 위에 있으면
 * 그 도로 형상을 따라가는 경로를 돌려준다(실제 TMAP 처럼). 시계도 가짜라 결과 파일이 매번 같다.
 * 공용 시험 파일:
 *   tests/fixtures/collection_plan_sample.json  ← Route Viewer tests/collection-loop-test.js 가 만든 계획 (같은 SHA-256 으로 검증)
 *   tests/fixtures/drive_result_sample.json     → Route Viewer 가 그대로 검증·수용하는지 본다 (route-viewer/tests/fixtures 로 복사)
 *   tests/fixtures/route_package_plan_sample.json → Android RoutePackageTest 가 계획 연결 패키지를 같은 해시로 검증
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const crypto = require('crypto');

const ROOT = path.join(__dirname, '..');
const HTML = fs.readFileSync(path.join(ROOT, 'index.html'), 'utf8');
const ROUTES = JSON.parse(fs.readFileSync(path.join(ROOT, 'routes.json'), 'utf8'));
const PLAN_FIXTURE = path.join(__dirname, 'fixtures', 'collection_plan_sample.json');
const RESULT_FIXTURE = path.join(__dirname, 'fixtures', 'drive_result_sample.json');
const PKG_FIXTURE = path.join(__dirname, 'fixtures', 'route_package_plan_sample.json');
const PLAN_TEXT = fs.readFileSync(PLAN_FIXTURE, 'utf8');

function extractFunction(name){
  const m = HTML.match(new RegExp('(async\\s+)?function ' + name + '\\s*\\('));
  assert.ok(m, name + ' 함수를 찾지 못했습니다');
  let depth = 0;
  for (let i = HTML.indexOf('{', m.index); i < HTML.length; i++){
    if (HTML[i] === '{') depth++;
    else if (HTML[i] === '}' && --depth === 0) return HTML.slice(m.index, i + 1);
  }
  throw new Error(name + ' 함수의 끝을 찾지 못했습니다');
}
function extractConst(name){
  const m = HTML.match(new RegExp('const ' + name + '\\s*=\\s*([^;]+);'));
  assert.ok(m, name + ' 상수를 찾지 못했습니다');
  return 'const ' + name + ' = ' + m[1] + ';';
}

const CONSTS = ['ROUTE_PKG_FORMAT', 'ROUTE_PKG_SCHEMA', 'ROUTE_PKG_C14N', 'ROUTE_PKG_MAX_BYTES', 'ROUTE_PKG_MAX_LEGS',
  'ROUTE_PKG_MAX_COORDS', 'ROUTE_PKG_MAX_STEPS', 'ROUTE_PKG_MAX_STR', 'TMAP_ROUTE_RETENTION_MS', 'FIXED_PKG_RETENTION_MS',
  'ROUTE_PKG_CLOCK_SKEW_MS', 'ROUTE_PKG_BOUNDS', 'ROUTE_PKG_SECRET_KEY', 'ROUTE_PKG_REGION_CODE', 'LOCKED_SC_KEY',
  'ROUTE_COMPARE_TOL_M', 'TURN_TYPE', 'NOT_A_TURN', 'DESC_HINTS', 'STEP_ALIGN_WINDOW_M', 'STEP_ALIGN_MAX_LATERAL_M',
  'START_HEADING_TAIL_M', 'START_HEADING_DISTINCT_M', 'START_HEADING_JOIN_M', 'START_HEADING_KINK_DEG', 'TMAP_MAX_PASS_POINTS',
  'OFF_ROUTE_DISTANCE_M', 'TRIP_LOG_DEFAULT_LABEL', 'TRIP_LOG_RECOMMENDED_LABEL', 'PROJECT_EMPTY_REGION', 'COURSE_SHORT_NAMES',
  'CP_FORMAT', 'DR_FORMAT', 'CP_SCHEMA', 'CP_MAX_ITEMS', 'CP_MAX_GEOMETRY', 'CP_MAX_PASSES', 'CP_MAX_NEIGHBORS', 'CP_MAX_NEIGHBOR_POINTS',
  'CP_TOLERANCE_M', 'CP_MIN_COVERAGE', 'CP_SAME_POINT_M', 'CP_SCENARIO_KEY', 'DR_SESSION_STALE_MS', 'DR_SAVE_THROTTLE_MS', 'DR_GAP_SEC', 'DR_JUMP_MS',
  'DR_VALID_ACC_M', 'DR_MAX_EVENTS', 'DR_KEEP_RESULTS', 'CP_TMAP_ATTEMPTS', 'CP_NO_RETRY_CAUSES', 'CP_CAUSE_LABEL', 'CP_ROUTE_LIMITS',
  'CP_EXPRESSWAY_RE', 'CP_DIR_LABEL', 'PASS_JUDGE_VERSION', 'PASS_JUDGE_DEFAULTS', 'CP_STATUS_LABEL'];
const FUNCS = ['c14n', 'sha256Hex', 'routePackageHash', 'routePackageCode', 'roundCoord', 'rpPoint', 'newRoutePackageId',
  'cleanRouteRequest', 'buildRoutePackage', 'findSecretKey', 'rpInBounds', 'validateRoutePackage', 'routePackageSummary',
  'lockedRouteFor', 'routeFor', 'isLockedScenarioKey', 'buildLockedScenario', 'activateRoutePackage', 'deactivateRoutePackage',
  'routePackageImportAction', 'receiveRoutePackageText', 'tmapRequestBody', 'parseTmapFeatures', 'distToPath', 'samplePath',
  'haversine', 'bearing', 'bearingDiff', 'cumulativeMeters', 'projectOnSegment', 'routeCandidates', 'alignRouteSteps',
  'resolveTurn', 'descAction', 'isActionable', 'cloneLatLngList', 'cloneRouteSteps', 'kstParts', 'splitScenarioKey', 'scenarioKeys',
  'isSectorScenario', 'normalizeAngle', 'applyStartParams', 'routeArrivalBearing', 'routeEndKinked', 'lsGet', 'lsSet', 'lsRemove',
  'fmtKstTime', 'esc',
  'detectLinkDocument', 'validateCollectionPlan', 'validateMustPass', 'mustPassText', 'cpStateLoad', 'cpStateSave', 'cpItem',
  'cpVisitLegs', 'cpMidPoints', 'cpLegObject', 'cpStartFrom', 'cpTmapOnce', 'cpRouteSource', 'cpRouteName', 'cpRouteOnce', 'cpPlanLive', 'cpLockPlan', 'cpUsePlan', 'cpSearchErrorText', 'cpPlanIsToday', 'cpNoticeApplied', 'cpDropStale', 'cpSearchVisit', 'cpSearchAll', 'cpReadiness',
  'buildPackageFromPlan', 'cpImportAction', 'receiveCollectionPlanText', 'cpApplyImport', 'cpMove', 'cpToggleSkip', 'cpNowInWindow',
  'renderCollectionPlanSection', 'renderDriveResultSection',
  'passJudge', 'routeTrack', 'cpRoadClass', 'cpRouteLimits', 'cpRouteCheck', 'cpItemVisits', 'cpClockMin', 'cpEstimate', 'cpPlanAdjustments',
  'verifyPlanPackage', 'cpToggleSkipDir',
  'cpRecordDirectionCheck', 'cpDirectionChecks', 'cpDropFailedVisits', 'buildRouteCheckDoc', 'exportRouteCheck', 'cpItemStatus',
  'newLinkId', 'drPkgPlanLink', 'drSave', 'drEvent', 'drStartSession', 'drSync', 'drOnFix', 'drOnOffRoute', 'drOnPause',
  'safeFileNamePart', 'vehicleFileLabel', 'driveContentLabel', 'tripLogFileStem', 'tripLogFilePrefix',
  'buildDriveResult', 'driveResultFileName', 'drFinalize', 'exportDriveResult', 'recoverDriveSession'];

const START = Date.parse('2026-09-17T00:30:00Z');   // 09:30 KST — 계획 날짜(2026-09-17)의 아침

/** 휴대폰 한 대. tmap(q, n) → { status?, coords? } 로 가짜 TMAP 응답을 정한다 */
function makePhone(opts){
  opts = opts || {};
  const storage = opts.storage || new Map();
  const clock = opts.clock || { t: START };
  const posts = [], toasts = [], fetches = [], alerts = [], downloads = [], logUploads = [];
  // 가짜 시계 — new Date()·Date.now() 가 clock.t 를 쓴다 (결과 파일이 매번 같게)
  const RealDate = Date;
  function FakeDate(...a){ return a.length ? new RealDate(...a) : new RealDate(clock.t); }
  FakeDate.now = () => clock.t; FakeDate.parse = RealDate.parse; FakeDate.UTC = RealDate.UTC; FakeDate.prototype = RealDate.prototype;
  const src = `
    const APP_VER = 'v4.3.0-test';
    const K = { routePackage: 'nav3-route-package', routeDraft: 'nav3-route-draft', collectionPlan: 'nav3-collection-plan',
                driveSession: 'nav3-drive-session', driveResults: 'nav3-drive-results', routeLimits: 'nav3-route-limits' };
    const TMAP = { routes: 'https://apis.openapi.sk.com/tmap/routes?version=1&format=json' };
    const appKey = 'SECRET-APPKEY-123';
    const vehicle = '토레스 2호차', user = '홍길동';
    const localStorage = { getItem: k => __st.has(k) ? __st.get(k) : null, setItem: (k, v) => __st.set(k, String(v)), removeItem: k => __st.delete(k) };
    ${CONSTS.map(extractConst).join('\n')}
    const SCENARIOS = __sc;
    const FIXED_ROUTES = {};
    let ACTIVE_PKG = null, restoringCheckpoint = false, routeImportPreview = null, routeMgrBusy = false, managerOpened = 0;
    let CP_STATE = null, cpImportPreview = null, DR_SESSION = null, drLastSaveAt = 0;
    let loc = '강남', scKey = 'a', legs = [], legIdx = 0, isPlaying = false;
    let progressM = 0, routeGeoM = 0, activeRouteLegId = null;
    const APP_MODE = __appMode, APP_NAMED_TRIP_LOG = false;
    const doneSet = new Set();
    function nearestIndex(){} nearestIndex.lastDistance = 5;
    function appPost(type, payload){ __posts.push([type, payload]); }
    function toast(t){ __toasts.push(t); }
    function alert(t){ __alerts.push(t); }
    function renderRoutePackageBadge(){} function renderRouteManager(){} function renderChips(){} function closeRouteManager(){ __closed.n++; } function driveRoutesAvailable(){ return false; } function openDriveRoutes(){} function clearRouteCompare(){} function cpReportFailure(){ __reported.n++; }
    function openRouteManager(keep){ managerOpened++; if (keep !== true) routeImportPreview = null; }
    function downloadBlob(text, name){ __downloads.push({ name, text }); }
    async function downloadTodayLog(options){ __logUploads.push(options); }
    function loadScenario(l, k){ loc = l; scKey = k; legs = (SCENARIOS[l][k] || {}).legs || []; legIdx = 0; }
    async function fetch(url, init){
      __fetches.push({ url, body: String(init && init.body || '') });
      const q = new URLSearchParams(String(init.body));
      const r = __tmap(q, __fetches.length);
      if (r.status && r.status !== 200) return { ok: false, status: r.status, json: async () => ({}) };
      return { ok: true, json: async () => tmapFeatures(r.coords) };
    }
    function tmapFeatures(coords){
      const s = coords[0], e = coords[coords.length - 1];
      return { features: [
        { type: 'Feature', geometry: { type: 'Point', coordinates: [s[1], s[0]] }, properties: { index: 0, totalDistance: Math.round(cumulativeMeters(coords).pop()), totalTime: 300, turnType: 200, description: '출발' } },
        { type: 'Feature', geometry: { type: 'LineString', coordinates: coords.map(p => [p[1], p[0]]) }, properties: { index: 1, distance: 100 } },
        { type: 'Feature', geometry: { type: 'Point', coordinates: [e[1], e[0]] }, properties: { index: 2, turnType: 201, description: '도착' } },
      ] };
    }
    ${FUNCS.map(extractFunction).join('\n')}
    this.api = {
      validateCollectionPlan, detectLinkDocument, validateMustPass, mustPassText, cpVisitLegs, cpMidPoints, cpSearchAll, cpReadiness,
      buildPackageFromPlan, cpImportAction, receiveCollectionPlanText, receiveRoutePackageText, cpApplyImport, cpMove, cpToggleSkip,
      cpStateLoad, renderCollectionPlanSection, renderDriveResultSection, validateRoutePackage, activateRoutePackage, deactivateRoutePackage,
      routePackageHash, routeFor, c14n, drSync, drOnFix, drOnOffRoute, drOnPause, drFinalize, drEvent, recoverDriveSession, buildDriveResult,
      cumulativeMeters, haversine, passJudge, routeTrack, cpRouteCheck, cpEstimate, cpPlanAdjustments, verifyPlanPackage, cpToggleSkipDir, cpItemVisits,
      buildRoutePackage, get importPreview(){ return routeImportPreview; }, cpUsePlan, cpPlanLive, get closed(){ return __closed.n; }, get reported(){ return __reported.n; },
      cpDropFailedVisits, cpDirectionChecks, buildRouteCheckDoc, cpItemStatus,
      get cp(){ return CP_STATE; }, set cp(v){ CP_STATE = v; }, get cpPreview(){ return cpImportPreview; },
      get session(){ return DR_SESSION; }, get active(){ return ACTIVE_PKG; }, get managerOpened(){ return managerOpened; },
      get legs(){ return legs; }, get scKey(){ return scKey; }, get loc(){ return loc; },
      set legIdx(v){ legIdx = v; }, get legIdx(){ return legIdx; }, set playing(v){ isPlaying = v; }, get playing(){ return isPlaying; },
      set progress(v){ activeRouteLegId = v.legId; routeGeoM = v.geoM; progressM = v.m; }, set offset(v){ nearestIndex.lastDistance = v; },
      doneSet, SCENARIOS,
    };
  `;
  const ctx = { __closed: { n: 0 }, __reported: { n: 0 }, __st: storage, __posts: posts, __toasts: toasts, __fetches: fetches, __alerts: alerts, __downloads: downloads, __appMode: !!opts.appMode, __logUploads: logUploads,
    __sc: JSON.parse(JSON.stringify(opts.scenarios || baseScenarios())), __tmap: opts.tmap || roadTmap(),
    Math, Number, Array, isFinite, String, Object, Set, Map, JSON, Date: FakeDate, URLSearchParams, URL, Promise, Uint32Array,
    crypto: { getRandomValues: a => { for (let i = 0; i < a.length; i++) a[i] = 987654321 + i; return a; } },
    console: { warn(){} } };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return Object.assign(ctx.api, { storage, posts, toasts, fetches, alerts, downloads, clock, logUploads });
}

function baseScenarios(){
  const sc = { 강남: { center: [37.5, 127.03], zoom: 13 }, 판교: { center: [37.38, 127.11], zoom: 13 }, 시흥: { center: [37.34, 126.73], zoom: 13 } };
  for (const [key, list] of Object.entries(ROUTES.customLegs)){
    const i = key.lastIndexOf('-'), r = key.slice(0, i), k = key.slice(i + 1);
    if (!sc[r]) continue;
    sc[r][k] = { name: (ROUTES.scMeta[key] || {}).name || k, legs: list.map(l => Object.assign({}, l)) };
  }
  return sc;
}

const PLAN = JSON.parse(PLAN_TEXT);
/** 샌드박스(다른 realm)의 배열·객체도 값으로 비교한다 */
const eq = (a, b, m) => assert.deepStrictEqual(JSON.parse(JSON.stringify(a)), JSON.parse(JSON.stringify(b)), m);
const dist = (a, b) => {
  const R = 6371000, rad = Math.PI / 180, dLat = (b[0] - a[0]) * rad, dLon = (b[1] - a[1]) * rad;
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(a[0] * rad) * Math.cos(b[0] * rad) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
};
/** 점에서 선(좌표 목록)까지 거리(m) — 짧은 구간이라 평면 근사 */
function nearLine(w, line){
  const kx = 111320 * Math.cos(w[0] * Math.PI / 180), ky = 110540;
  let best = Infinity;
  for (let i = 0; i < line.length - 1; i++){
    const ax = (line[i][1] - w[1]) * kx, ay = (line[i][0] - w[0]) * ky, bx = (line[i + 1][1] - w[1]) * kx, by = (line[i + 1][0] - w[0]) * ky;
    const dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
    const t = l2 ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / l2)) : 0;
    best = Math.min(best, Math.hypot(ax + dx * t, ay + dy * t));
  }
  return best;
}
/** 계획 도로(양방향)를 아는 가짜 TMAP — 도착점이 그 도로 끝이고 경유점이 도로 위면 도로 형상을 따라간다 */
function roadTmap(o){
  o = o || {};
  const directed = [];
  (o.plan || PLAN).items.forEach(it => { directed.push(it.mustPass.path); directed.push(it.mustPass.path.slice().reverse()); });
  return (q, n) => {
    if (o.fail && o.fail(q, n)) return { status: 500 };
    const s = [Number(q.get('startY')), Number(q.get('startX'))], e = [Number(q.get('endY')), Number(q.get('endX'))];
    const pass = (q.get('passList') || '').split('_').filter(Boolean).map(t => { const [x, y] = t.split(',').map(Number); return [y, x]; });
    const road = directed.find(p => dist(p[p.length - 1], e) < 3 && pass.every(w => nearLine(w, p) < 30));
    let coords = road ? [s].concat(road) : [s].concat(pass, [e]);
    if (o.shift && o.shift(q, n)){
      // 도로와 나란한 옆길 — 도로 방향에 수직으로 66m (위도만 옮기면 비스듬한 도로에서는 25m 안에 남을 수 있다)
      const a = road ? road[0] : s, b = road ? road[road.length - 1] : e;
      const brg = Math.atan2((b[1] - a[1]) * Math.cos(a[0] * Math.PI / 180), b[0] - a[0]) + Math.PI / 2;
      const dLat = 66 * Math.cos(brg) / 111320, dLng = 66 * Math.sin(brg) / (111320 * Math.cos(a[0] * Math.PI / 180));
      coords = coords.map((p, i) => (i === 0 || i === coords.length - 1) ? p : [p[0] + dLat, p[1] + dLng]);
    }
    if (o.reverse && o.reverse(q, n) && road) coords = road.slice().reverse();   // 반대 차로로 거꾸로 달리는 경로
    return { coords };
  };
}

function resealed(mut){
  const p = makePhone();
  const plan = JSON.parse(PLAN_TEXT);
  mut(plan);
  delete plan.integrity;
  plan.integrity = { algorithm: 'SHA-256', sha256: p.routePackageHash(plan) };
  return plan;
}

async function lockedPhone(opts){
  const p = makePhone(opts);
  assert.strictEqual(p.receiveRoutePackageText(PLAN_TEXT, 'collectionplan.json'), true);
  p.cpApplyImport();
  const r = await p.cpSearchAll();
  eq(r.failed, []);
  const pkg = p.buildPackageFromPlan(p.cp, new Date(p.clock.t));
  const v = p.validateRoutePackage(pkg, new Date(p.clock.t));
  assert.ok(v.ok, v.errors.join(','));
  p.activateRoutePackage(v, { select: true, silent: true });
  return { p, pkg, v };
}

/** 확정 경로를 처음부터 끝까지 달린다 (1초마다 측위). stopAfter 구간까지만 달리면 멈춘다 */
function drive(p, o){
  o = o || {};
  p.playing = true;
  p.drSync();
  const n = o.stopAfter != null ? o.stopAfter : p.legs.length;
  for (let i = 0; i < n; i++){
    p.legIdx = i;
    const r = p.routeFor(p.legs[i].id);
    const cum = p.cumulativeMeters(r.coords), total = cum[cum.length - 1];
    let k = 0;
    for (let m = 0; m <= total; m += 8){   // 8m/s ≈ 29km/h
      while (k < r.coords.length - 2 && cum[k + 1] < m) k++;
      const a = r.coords[k], b = r.coords[k + 1], t = Math.min(1, (m - cum[k]) / ((cum[k + 1] - cum[k]) || 1));
      p.clock.t += 1000;
      p.progress = { legId: p.legs[i].id, geoM: total, m };
      p.drOnFix(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, 6);
    }
    p.doneSet.add(i);
    p.drSync();
  }
}

/* ── 계획 받기 ── */

test('Route Viewer 가 만든 수집 계획을 같은 SHA-256 으로 검증한다 (정규 직렬화 공용)', () => {
  const p = makePhone();
  const v = p.validateCollectionPlan(PLAN_TEXT);
  assert.ok(v.ok, v.errors.join(','));
  assert.strictEqual(v.hash, PLAN.integrity.sha256);
  assert.strictEqual(v.hash, crypto.createHash('sha256').update(p.c14n(Object.assign({}, PLAN, { integrity: undefined })), 'utf8').digest('hex'));
  assert.match(v.code, /^[0-9A-F]{4}-[0-9A-F]{4}$/);
  assert.strictEqual(p.detectLinkDocument(PLAN_TEXT), 'plan');
});

test('손상·위조·비밀정보·형식 오류 계획은 받지 않는다', () => {
  const p = makePhone();
  const bad = JSON.parse(PLAN_TEXT); bad.items[0].mustPass.path[1][0] += 0.0001;
  assert.match(p.validateCollectionPlan(JSON.stringify(bad)).errors[0], /SHA-256/);
  const sec = JSON.parse(PLAN_TEXT); sec.source.appKey = 'x';
  assert.match(p.validateCollectionPlan(JSON.stringify(sec)).errors[0], /비밀정보/);
  assert.match(p.validateCollectionPlan(JSON.stringify(resealed(x => { x.coordOrder = 'lng,lat'; }))).errors.join(), /좌표 순서/);
  assert.match(p.validateCollectionPlan(JSON.stringify(resealed(x => { x.items = []; }))).errors.join(), /항목/);
  assert.match(p.validateCollectionPlan(JSON.stringify(resealed(x => { x.items[0].passes = 25; }))).errors.join(), /반복/);
  assert.match(p.validateCollectionPlan(JSON.stringify(resealed(x => { x.items[0].visits = x.items[0].visits.slice(1); }))).errors.join(), /방문별 방향/);
  // 반복 상한은 이제 20회 — 예전 5회 고정 상한으로 거부하지 않는다 (P1-3)
  assert.ok(PLAN.items.some(it => it.passes > 5) && p.validateCollectionPlan(PLAN_TEXT).ok);
  assert.match(p.validateCollectionPlan('{"format":"x"}').errors[0], /수집 계획/);
  assert.match(p.validateCollectionPlan('not json').errors[0], /JSON/);
  // 이 앱에 없는 지역 — 계획은 맞아도 받지 않는다
  const seocho = resealed(x => { x.region = '서초'; });
  assert.strictEqual(p.receiveCollectionPlanText(JSON.stringify(seocho)), false);
  assert.match(p.alerts.pop(), /없는 지역/);
});

test('같은 열기 경로(파일·카카오톡·Quick Share)로 들어온 계획 → 미리보기 → 확인 후 적용 · 같은 계획 재수신 · 버전 충돌', () => {
  const p = makePhone();
  assert.strictEqual(p.receiveRoutePackageText(PLAN_TEXT, 'collectionplan_x.json'), true);
  assert.ok(p.cpPreview && p.cpPreview.v.ok);
  assert.strictEqual(p.cp, null, '확인 전에는 적용하지 않는다');
  assert.strictEqual(p.managerOpened, 1);
  assert.match(p.renderCollectionPlanSection(), /불러올 수집 계획[\s\S]*이 계획 쓰기/);
  p.cpApplyImport();
  assert.strictEqual(p.cp.plan.planId, PLAN.planId);
  eq(p.cp.order, PLAN.items.map(i => i.itemId));
  // 같은 계획 다시 — 아무것도 바꾸지 않는다
  p.receiveRoutePackageText(PLAN_TEXT);
  assert.strictEqual(p.cpPreview.action.action, 'same');
  // 같은 planId·버전인데 내용이 다르면 거부
  const forged = resealed(x => { x.items[0].score = 1; });
  assert.strictEqual(p.receiveCollectionPlanText(JSON.stringify(forged)), false);
  assert.match(p.alerts.pop(), /내용이 다릅니다/);
  // 주행 결과 파일을 잘못 열면 알려만 준다
  assert.strictEqual(p.receiveRoutePackageText(JSON.stringify({ format: 'nav-app-drive-result' }), 'driveresult.json'), false);
  assert.match(p.alerts.pop(), /Route Viewer/);
  // 앱을 다시 열어도 계획이 남는다 (localStorage)
  const again = makePhone({ storage: p.storage });
  assert.strictEqual(again.cpStateLoad().plan.planId, PLAN.planId);
});

test('방문 펼치기 — 반복 횟수만큼, 양방향은 회차마다 방향을 바꾸고, 한 방향 반복은 진입 이동 구간을 따로 둔다', () => {
  const p = makePhone();
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  const visits = p.cpVisitLegs(p.cp);
  const collect = visits.filter(v => v.kind === 'collect');
  assert.strictEqual(collect.length, PLAN.items.reduce((s, it) => s + it.passes, 0));
  assert.strictEqual(new Set(visits.map(v => v.legId)).size, visits.length);
  assert.ok(visits.every(v => /^[A-Za-z0-9._-]{1,64}$/.test(v.legId)));
  const first = collect.filter(v => v.item.itemId === PLAN.items[0].itemId);
  assert.strictEqual(PLAN.items[0].direction.id, 'both');
  eq(first[1].path[0], first[0].path[first[0].path.length - 1], '양방향 2회차는 1회차 끝에서 반대로');
  assert.ok(!visits.some(v => v.kind === 'approach'), '양방향만 있으면 따로 이동 구간이 없다');
  // 한 방향 2회 — 끝에서 다시 진입점으로 가는 구간이 생긴다 (출발=도착 TMAP 탐색을 피한다)
  const oneWay = makePhone();
  oneWay.receiveCollectionPlanText(JSON.stringify(resealed(x => { x.items = [x.items[0]]; x.items[0].direction = { id: 'forward', label: '정방향' }; x.items[0].passes = 2;
    x.items[0].visits = [{ passNo: 1, direction: 'forward' }, { passNo: 2, direction: 'forward' }]; })));
  oneWay.cpApplyImport();
  const v2 = oneWay.cpVisitLegs(oneWay.cp);
  eq(v2.map(v => v.legId), ['CP-1-1', 'CP-1-2-A', 'CP-1-2']);
  eq(v2[1].end, v2[2].path[0]);
});

test('필수 구간 검증 — 같은 길 통과 · 반대 방향 · 옆길(66m) · 절반만', () => {
  const p = makePhone();
  const path = PLAN.items[0].mustPass.path;
  const ok = p.validateMustPass(path, path);
  assert.ok(ok.ok && ok.coverage === 1);
  const rev = p.validateMustPass(path.slice().reverse(), path);
  assert.ok(!rev.ok && !rev.directionOk && rev.coverageAny >= 0.8, JSON.stringify(rev));
  assert.match(p.mustPassText(rev), /방향 반대/);
  const side = p.validateMustPass(path.map(q => [q[0] + 0.0006, q[1]]), path);
  assert.ok(!side.ok && side.coverage === 0);
  const near = p.validateMustPass(path.map(q => [q[0] + 0.00015, q[1]]), path);   // 약 17m — 허용 25m 안
  assert.ok(near.ok, '차로 폭만큼 떨어진 것은 통과');
  const cum = p.cumulativeMeters(path), half = path.filter((q, i) => cum[i] <= cum[cum.length - 1] / 2);
  const h = p.validateMustPass(half, path);
  assert.ok(!h.ok && h.coverage > 0.3 && h.coverage < 0.8, JSON.stringify(h));
});

test('TMAP 경로 만들기·검증 → 확정 — 계획 연결 정보가 패키지에 들어가고 appKey 는 없다', async () => {
  const { p, pkg, v } = await lockedPhone();
  const visits = p.cpVisitLegs(p.cp);
  assert.strictEqual(pkg.legs.length, visits.length);
  eq(pkg.plan, { planId: PLAN.planId, planVersion: PLAN.planVersion, planHash: PLAN.integrity.sha256 });
  pkg.legs.forEach((l, i) => {
    assert.strictEqual(l.legId, visits[i].legId);
    assert.strictEqual(l.planItemId, visits[i].item.itemId);
    assert.strictEqual(l.segmentId, visits[i].item.segmentId);
    assert.strictEqual(l.passNo, visits[i].passNo);
    assert.strictEqual(l.scenarioKey, '강남-CP');
    assert.strictEqual(l.source, 'tmap');
    if (l.legKind === 'collect') assert.ok(l.mustPassCheck.coveragePct >= 80, l.legId + ' ' + l.mustPassCheck.coveragePct);
    assert.ok(l.request.passList.length >= 1 && l.request.passList.length <= 5);
  });
  assert.ok(!JSON.stringify(pkg).includes('SECRET-APPKEY'), '패키지에 appKey 가 없다');
  assert.ok(p.fetches.every(f => f.body.includes('appKey=SECRET-APPKEY-123')), 'appKey 는 TMAP 요청에만');
  // 확정 경로 시나리오(강남-P)로 그 순서 그대로 달린다
  assert.strictEqual(p.scKey, 'P');
  eq(p.legs.map(l => l.id), visits.map(x => x.legId));
  assert.strictEqual(p.routeFor(visits[0].legId).coords.length, pkg.legs[0].route.coords.length);
  // 앞 방문 끝 → 다음 방문 시작이 이어진다
  for (let i = 1; i < pkg.legs.length; i++){
    eq([pkg.legs[i].start.lat, pkg.legs[i].start.lng], [pkg.legs[i - 1].end.lat, pkg.legs[i - 1].end.lng]);
  }
  assert.ok(v.code);
  const html = p.renderCollectionPlanSection();
  assert.match(html, /경로 (\d+)\/\1/);
  assert.match(html, /모든 방문 경로가 추천 도로를 지나는 것을 확인/);
  assert.match(html, /권장 \d\d:\d\d~\d\d:\d\d/);
  // 주행자는 추천 계획을 바꿀 수 없다 — 순서·빼기·방향 빼기·지우기 버튼이 없다
  assert.doesNotMatch(html, /cp-up|cp-down|cp-skip|cp-skipdir|cp-drop-failed|cp-clear/);
  assert.match(html, /순서·구간은 태블릿에서 바꿀 수 없습니다/);
  assert.match(html, /TMAP 합계 \d+\.\dkm/);
  // Android 공용 시험 파일 (계획 연결 패키지)
  const text = JSON.stringify(pkg, null, 1) + '\n';
  if (process.env.UPDATE_FIXTURES || !fs.existsSync(PKG_FIXTURE)) fs.writeFileSync(PKG_FIXTURE, text);
  assert.strictEqual(JSON.parse(fs.readFileSync(PKG_FIXTURE, 'utf8')).integrity.sha256, pkg.integrity.sha256,
    '규칙이 바뀌었으면 UPDATE_FIXTURES=1 로 다시 만들고 Android RoutePackageTest 도 확인하세요');
});

test('첫 TMAP 경로가 추천 도로를 비켜 가면 경유점을 늘려 다시 탐색한다 (2번째 시도)', async () => {
  const p = makePhone({ tmap: roadTmap({ shift: (q, n) => {
    const k = (q.get('passList') || '').split('_').filter(Boolean).length;
    return k <= 3;   // 첫 시도(구간 중간 2개 + 진입점) 요청만 옆길로 — 두 번째 시도는 중간 4개
  } }) });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  const r = await p.cpSearchAll();
  eq(r.unverified, []);
  const c = Object.values(p.cp.cands);
  assert.ok(c.every(x => x.check.ok && x.attempt === 2), c.map(x => x.attempt).join(','));
  assert.ok(p.cpReadiness(p.cp).ok);
});

test('이 계획 쓰기 한 번 — 받기 → 경로 만들기 → 검증 → 확정까지 묻지 않고 끝난다 · 같은 계획은 다시 하지 않는다', async () => {
  const p = makePhone();
  assert.strictEqual(p.receiveRoutePackageText(PLAN_TEXT, 'collectionplan.json'), true);
  assert.ok(p.cpPreview);
  assert.match(p.renderCollectionPlanSection(), /data-rp="cp-use">이 계획 쓰기/);
  await p.cpUsePlan();
  assert.ok(p.active, '확정 경로가 켜졌다');
  assert.strictEqual(p.scKey, 'P');
  assert.ok(p.cpPlanLive());
  assert.strictEqual(p.closed, 1, '경로 관리 창을 닫는다');
  eq(p.alerts, []);
  assert.ok(p.toasts.some(t => /주행 경로를 정했습니다/.test(t)));
  assert.doesNotMatch(p.renderCollectionPlanSection(), /data-rp="cp-use"/);
  // 같은 파일을 또 받으면 — 이미 주행 중이라고만 알리고 버튼이 없다
  const n = p.fetches.length;
  p.receiveRoutePackageText(PLAN_TEXT, 'collectionplan.json');
  assert.match(p.renderCollectionPlanSection(), /이미 이 계획으로 주행 중입니다/);
  assert.doesNotMatch(p.renderCollectionPlanSection(), /data-rp="cp-use"/);
  assert.strictEqual(p.fetches.length, n);
});

test('이 계획 쓰기 — 그대로 달릴 수 없으면 확정하지 않고 관리자에게 알린 뒤 주행자에게 기다리라고만 한다', async () => {
  const p = makePhone({ tmap: roadTmap({ shift: () => true }) });
  p.receiveRoutePackageText(PLAN_TEXT, 'collectionplan.json');
  await p.cpUsePlan();
  assert.strictEqual(p.active, null);
  assert.strictEqual(p.reported, 1);
  assert.strictEqual(p.alerts.length, 1);
  assert.match(p.alerts[0], /쓸 수 없습니다[\s\S]*관리자에게 자동으로 알렸습니다 — 다른 계획을 고르세요/);
  // 쓸 수 없는 계획은 남기지 않는다 — 받기 전 상태(계획 없음)로 돌아간다
  assert.strictEqual(p.cp, null);
  assert.strictEqual(p.renderCollectionPlanSection(), '');
});

test('오늘 계획이 아니면 — 쓰지 못하고 다른 계획을 고르라고만 한다 (이 계획 쓰기 버튼 없음)', async () => {
  const p = makePhone();
  const html0 = (p.receiveRoutePackageText(PLAN_TEXT), p.renderCollectionPlanSection());
  assert.match(html0, /data-rp="cp-use"/);
  p.clock.t += 24 * 3600 * 1000;   // 다음 날
  const html = p.renderCollectionPlanSection();
  assert.match(html, /오늘\(2026-09-18\) 계획이 아니라 쓸 수 없습니다\. 다른 계획을 고르세요/);
  assert.doesNotMatch(html, /data-rp="cp-use"/);
  await p.cpUsePlan();
  assert.strictEqual(p.cp, null);
  assert.strictEqual(p.active, null);
  assert.match(p.alerts[0], /오늘 계획이 아니라 쓸 수 없습니다/);
  assert.strictEqual(p.fetches.length, 0);
});

test('끝내 추천 도로를 지나지 않으면 "검증 실패" — 확정하지 않는다 · 반대 방향도 실패', async () => {
  const p = makePhone({ tmap: roadTmap({ shift: () => true }) });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  const r = await p.cpSearchAll();
  assert.strictEqual(r.unverified.length, p.cpVisitLegs(p.cp).length);
  assert.ok(Object.values(p.cp.cands).every(c => c.attempt === 1 || !c.check.ok));
  assert.throws(() => p.buildPackageFromPlan(p.cp, new Date(p.clock.t)), /필수 구간 검증/);
  assert.match(p.renderCollectionPlanSection(), /🔁 다시 시도/);
  assert.match(p.renderCollectionPlanSection(), /그대로 쓸 수 없습니다/);
  assert.doesNotMatch(p.renderCollectionPlanSection(), /data-rp="cp-lock"/);
  const rev = makePhone({ tmap: roadTmap({ reverse: () => true }) });
  rev.receiveCollectionPlanText(PLAN_TEXT); rev.cpApplyImport();
  await rev.cpSearchAll();
  assert.ok(Object.values(rev.cp.cands).every(c => !c.check.ok && !c.check.directionOk));
  // 반대 방향으로만 지나는 경로는 경유점을 늘려도 나아지지 않는다 — 그 방문은 한 번만 부르고 원인을 남긴다 (P1-2)
  assert.ok(Object.values(rev.cp.cands).every(c => c.attempts === 1 && c.cause === 'direction_unreachable'), JSON.stringify(Object.values(rev.cp.cands).map(c => [c.attempts, c.cause])));
  assert.match(rev.renderCollectionPlanSection(), /방향 반대/);
});

test('TMAP 오류 — 직선으로 대신하지 않고 "경로 없음"으로 남는다', async () => {
  const p = makePhone({ tmap: roadTmap({ fail: () => true }) });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  const r = await p.cpSearchAll();
  assert.strictEqual(r.failed.length, p.cpVisitLegs(p.cp).length);
  eq(Object.keys(p.cp.cands), []);
  assert.throws(() => p.buildPackageFromPlan(p.cp, new Date(p.clock.t)), /TMAP 경로가 없는/);
});

test('순서 바꾸기·항목 빼기 — 탐색 결과를 지우고 다시 탐색하게 한다', async () => {
  const p = makePhone();
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  await p.cpSearchAll();
  assert.ok(p.cpReadiness(p.cp).ok);
  const second = p.cp.order[1];
  p.cpMove(second, -1);
  assert.strictEqual(p.cp.order[0], second);
  eq(Object.keys(p.cp.cands), []);
  p.cpToggleSkip(second);
  assert.ok(!p.cpVisitLegs(p.cp).some(v => v.item.itemId === second));
  await p.cpSearchAll();
  const pkg = p.buildPackageFromPlan(p.cp, new Date(p.clock.t));
  assert.ok(!pkg.legs.some(l => l.planItemId === second));
  assert.ok(pkg.legs[0].planItemId !== second);
});

/* ── 주행 결과 ── */

function checkResultShape(r, p){
  assert.strictEqual(r.format, 'nav-app-drive-result');
  assert.strictEqual(r.schemaVersion, 1);
  assert.match(r.resultId, /^dr-\d{8}-[A-Za-z0-9]+$/);
  assert.match(r.sessionId, /^ds-\d{8}-[A-Za-z0-9]+$/);
  assert.strictEqual(r.vehicle, '토레스 2호차');
  assert.match(r.driveDate, /^\d{4}-\d{2}-\d{2}$/);
  const body = Object.assign({}, r); delete body.integrity;
  assert.strictEqual(r.integrity.sha256, crypto.createHash('sha256').update(p.c14n(body), 'utf8').digest('hex'));
  const text = JSON.stringify(r);
  assert.ok(!/"(user|driver|name)"\s*:/.test(text.replace(/"name":"nav-app"/, '')), '사람 이름 항목이 없다');
  assert.ok(!text.includes('홍길동'), '로그인 이름이 들어가지 않는다');
  assert.ok(!text.includes('SECRET-APPKEY'));
  assert.ok(!/"coords"|"lat"\s*:/.test(text), 'GPS 원본 좌표를 넣지 않는다 (원본은 주행기록 엑셀)');
  assert.strictEqual(r.gpsSource.kind, 'nav-app-trip-log');
  // 예상 이름(참고용) — 실제 파일 이름처럼 보이는 fileNamePrefix 칸은 두지 않는다 (이름 규칙은 trip_log_name.test.js)
  assert.match(r.gpsSource.expectedFileNamePrefix, /^토레스2호차_\d{8}_[^_.]+$/);
  assert.ok(!('fileNamePrefix' in r.gpsSource));
}

test('계획 연결 확정 경로로 끝까지 달리면 "완료"로 마감 — 결과 파일 저장·내보내기 (공용 시험 파일)', async () => {
  const { p, pkg } = await lockedPhone();
  drive(p);
  assert.strictEqual(p.session, null, '모든 구간을 마치면 세션을 닫는다');
  const saved = p.storage.get('nav3-drive-results');
  const r = JSON.parse(saved)[0];
  checkResultShape(r, p);
  assert.strictEqual(r.endReason, 'completed');
  eq(r.plan, pkg.plan);
  eq(r.routePackage, { packageId: pkg.packageId, routeVersion: 1, sha256: pkg.integrity.sha256 });
  assert.ok(r.legs.every(l => l.status === 'completed' && l.maxProgressPct === 100));
  eq(r.legs.map(l => l.planItemId), pkg.legs.map(l => l.planItemId));
  assert.ok(r.summary.fixes > 100 && r.summary.validRatio === 100 && r.summary.jumps === 0 && r.summary.gaps === 0);
  assert.ok(Math.abs(r.summary.distanceKm - pkg.legs.reduce((s, l) => s + l.route.totalM, 0) / 1000) < 0.3, String(r.summary.distanceKm));
  assert.strictEqual(r.gpsSource.fromTime, '09:30:00');
  const d = p.downloads.pop();
  assert.strictEqual(d.name, 'driveresult_' + r.driveDate + '_토레스2호차_' + r.sessionId + '.json');
  eq(JSON.parse(d.text), r);
  // Route Viewer 가 그대로 검증하는지 보는 공용 파일
  const text = JSON.stringify(r, null, 1) + '\n';
  if (process.env.UPDATE_FIXTURES || !fs.existsSync(RESULT_FIXTURE)) fs.writeFileSync(RESULT_FIXTURE, text);
  assert.strictEqual(JSON.parse(fs.readFileSync(RESULT_FIXTURE, 'utf8')).integrity.sha256, r.integrity.sha256,
    '규칙이 바뀌었으면 UPDATE_FIXTURES=1 로 다시 만들고 route-viewer/tests/fixtures 에도 복사하세요');
  assert.match(p.renderDriveResultSection(), /최근 주행 결과[\s\S]*completed/);
});

test('수동 종료 — 마친 구간·하던 구간·안 한 구간이 구분된다 · 이탈·일시정지 기록', async () => {
  const { p } = await lockedPhone();
  drive(p, { stopAfter: 1 });
  p.legIdx = 1; p.clock.t += 1000; p.progress = { legId: p.legs[1].id, geoM: 500, m: 120 }; p.drOnFix(37.49, 127.02, 5);
  p.drOnOffRoute(140);
  p.playing = false; p.drOnPause(false);
  assert.match(p.renderDriveResultSection(), /수집 주행 기록 중[\s\S]*dr-finish/);
  const r = p.drFinalize('manual_stop');
  assert.strictEqual(r.endReason, 'manual_stop');
  assert.strictEqual(r.legs[0].status, 'completed');
  assert.strictEqual(r.legs[1].status, 'partial');
  assert.ok(r.legs[1].maxProgressPct > 0 && r.legs[1].maxProgressPct < 100);
  assert.strictEqual(r.legs[1].offRouteCount, 1);
  assert.ok(r.legs.slice(2).every(l => l.status === 'not_started'));
  assert.strictEqual(r.summary.pauses, 1);
  assert.strictEqual(r.summary.offRouteEvents, 1);
  assert.ok(r.summary.jumps >= 1, '구간 끝에서 멀리 튄 측위는 점프로 센다');
  assert.ok(r.events.some(e => e.type === 'off_route') && r.events.some(e => e.type === 'pause'));
  checkResultShape(r, p);
});

test('Android 주행 종료는 GPS 기록을 보존하며 자동 전달한다', async () => {
  const { p } = await lockedPhone({ appMode: true });
  drive(p, { stopAfter: 1 });
  p.drFinalize('manual_stop');
  await Promise.resolve();
  assert.equal(p.logUploads.length, 1);
  assert.equal(p.logUploads[0].preserve, true);
});

test('앱이 죽었다가 다시 열림 — 오래됐으면 "중단"(마지막 heartbeat 시각), 최근이면 이어서, 확정 경로가 없으면 "재시작"', async () => {
  const { p } = await lockedPhone();
  drive(p, { stopAfter: 1 });
  // 저장된 heartbeat (측위마다가 아니라 10초마다 남긴다 — 마감 시각은 저장된 값)
  const hb = JSON.parse(p.storage.get('nav3-drive-session')).lastHeartbeatAt;
  // 그대로 앱이 죽었다 — 같은 저장소로 2시간 뒤 다시 연다
  const clock2 = { t: p.clock.t + 2 * 3600 * 1000 };
  const later = makePhone({ storage: p.storage, clock: clock2 });
  later.activateRoutePackage(later.validateRoutePackage(JSON.parse(p.storage.get('nav3-route-package')), new Date(clock2.t)), { silent: true });
  const r = later.recoverDriveSession(new Date(clock2.t));
  assert.strictEqual(r.endReason, 'interrupted');
  assert.strictEqual(r.endedAt, hb);
  assert.ok(r.events.some(e => e.type === 'app_restart'));
  assert.ok(!later.storage.has('nav3-drive-session'));
  checkResultShape(r, later);

  // 3분 만에 다시 열면 이어서 기록한다
  const b = await lockedPhone();
  drive(b.p, { stopAfter: 1 });
  const clock3 = { t: b.p.clock.t + 3 * 60 * 1000 };
  const soon = makePhone({ storage: b.p.storage, clock: clock3 });
  soon.activateRoutePackage(soon.validateRoutePackage(JSON.parse(b.p.storage.get('nav3-route-package')), new Date(clock3.t)), { silent: true });
  assert.strictEqual(soon.recoverDriveSession(new Date(clock3.t)), null);
  assert.ok(soon.session && soon.session.events.some(e => e.type === 'app_restart' && e.resumed));
  assert.strictEqual(soon.session.legs[0].status, 'completed', '마친 구간 기록이 남아 있다');

  // 확정 경로가 사라졌으면(만료·해제) 재시작으로 마감
  const c = await lockedPhone();
  drive(c.p, { stopAfter: 1 });
  const gone = makePhone({ storage: c.p.storage, clock: { t: c.p.clock.t + 60 * 1000 } });
  const rg = gone.recoverDriveSession(new Date(c.p.clock.t + 60 * 1000));
  assert.strictEqual(rg.endReason, 'app_restart');
});

test('주행 중 확정 경로를 해제·교체하면 세션을 수동 종료로 마감한다 · 계획 없는 확정 경로는 세션을 열지 않는다', async () => {
  const { p } = await lockedPhone();
  drive(p, { stopAfter: 1 });
  p.deactivateRoutePackage();
  const r = JSON.parse(p.storage.get('nav3-drive-results'))[0];
  assert.strictEqual(r.endReason, 'manual_stop');
  assert.ok(r.events.some(e => e.type === 'package_changed'));
  assert.strictEqual(p.session, null);
  // 계획 없이 확정한 경로(보조자가 고른 시나리오 묶음)로 달릴 때는 주행 결과를 만들지 않는다
  const plain = JSON.parse(p.storage.get('nav3-drive-results'))[0] && JSON.parse(JSON.stringify(
    p.validateRoutePackage(JSON.parse(fs.readFileSync(PKG_FIXTURE, 'utf8')), new Date(p.clock.t)).pkg));
  delete plain.plan; delete plain.integrity;
  plain.integrity = { algorithm: 'SHA-256', sha256: p.routePackageHash(plain) };
  p.activateRoutePackage(p.validateRoutePackage(plain, new Date(p.clock.t)), { select: true, silent: true });
  p.playing = true; p.legIdx = 0;
  p.drOnFix(37.49, 127.02, 5);
  assert.strictEqual(p.session, null);
});

/* ── 연결 지점 (실제 화면 코드) ── */

test('주행 화면·앱 연결에 세션이 이어져 있다', () => {
  assert.match(extractFunction('onGps'), /drOnFix\(lat, lng, acc\)/);
  assert.match(extractFunction('checkOffRoute'), /drOnOffRoute\(d\)/);
  assert.match(extractFunction('completeLeg'), /nextLeg\(\);\s*drSync\(\);/);
  assert.match(extractFunction('togglePlay'), /drOnPause\(isPlaying\);\s*drSync\(\);/);
  assert.match(extractFunction('enterApp'), /CP_STATE = cpStateLoad\(\);\s*recoverDriveSession\(\);/);
  assert.match(HTML, /onGuidance\(json\)\{[\s\S]*?d\.finished && legs\[legIdx\]\) doneSet\.add\(legIdx\)[\s\S]*?drSync\(\)/);
  assert.match(extractFunction('onRouteManagerAction'), /'cp-search', 'cp-research', 'cp-retry-failed', 'cp-lock'/);
  assert.doesNotMatch(extractFunction('renderCollectionPlanSection'), /QR|업로드|서버/);
  const web = fs.readFileSync(path.join(ROOT, 'android/app/src/main/kotlin/com/navapp/auto/phone/WebActivity.kt'), 'utf8');
  assert.match(web, /startsWith\("driveresult_"\) \|\| it\.startsWith\("routecheck_"\) \}\) \{ saveDriveResult\(d\); return \}/);
  assert.match(web, /put\("finished", !g && AppState\.guidance\.lastStopReason == Guidance\.StopReason\.FINISHED\)/);
});

/* ── 안정화 (2026-10-17) — 통과 판정 공통 규격 · 방향별 수집 · 반복·예상 · 받은 패키지 재검증 · 우회 ── */

const JUDGE_CASES = JSON.parse(fs.readFileSync(path.join(__dirname, 'fixtures', 'pass_judge_cases.json'), 'utf8'));

test('통과 판정 공통 규격(nav-app-pass-v1) — Route Viewer 가 만든 사례를 숫자까지 같게 판정한다 (합성 궤적)', () => {
  const p = makePhone();
  assert.strictEqual(JUDGE_CASES.judge, 'nav-app-pass-v1');
  const pick = r => ({ coverage: r.coverage, cells: r.cells, seconds: r.seconds, windowSeconds: r.windowSeconds, passes: r.passes, windowPasses: r.windowPasses, partials: r.partials });
  JUDGE_CASES.cases.forEach(c => {
    const j = p.passJudge(c.track, c.path, c.options);
    const got = { totalCells: j.totalCells, points: j.points, used: j.used, jumps: j.jumps, gaps: j.gaps, runs: j.runs, onTarget: j.onTarget, onNeighbor: j.onNeighbor,
      unknownHeading: j.unknownHeading, forward: pick(j.forward), backward: pick(j.backward) };
    eq(got, c.result, c.name + ' — ' + c.desc);
  });
  // 뜻으로도 확인 — 역방향은 정방향이 아니다 · 반대 차도(옆 도로)는 대상 도로가 아니다 · 공백·점프·잡음이 통과를 부풀리지 않는다
  const by = n => p.passJudge(JUDGE_CASES.cases.find(c => c.name === n).track, JUDGE_CASES.cases.find(c => c.name === n).path, JUDGE_CASES.cases.find(c => c.name === n).options);
  assert.strictEqual(by('reverse').forward.passes, 0);
  assert.strictEqual(by('twin_carriageway_with_neighbor').backward.passes, 0);
  assert.strictEqual(by('side_road_30m').forward.cells, 0);
  assert.strictEqual(by('coverage_75').forward.passes, 0);
  assert.strictEqual(by('coverage_82').forward.passes, 1);
  assert.strictEqual(by('offset_24m').forward.passes, 1);
  assert.strictEqual(by('offset_26m').forward.passes, 0);
  assert.strictEqual(by('gap_90s_split').forward.passes, 0);
  assert.strictEqual(by('jumps').forward.passes, 1);
  assert.strictEqual(by('slow_noisy').forward.passes, 1);
  assert.strictEqual(by('slow_noisy').backward.passes, 0);
});

test('통과 판정 코드가 Route Viewer 와 글자 그대로 같다 (옆에 route-viewer 저장소가 있을 때)', t => {
  const rv = path.join(ROOT, '..', 'route-viewer', 'src', 'js', 'collection-loop.js');
  if (!fs.existsSync(rv)) { t.skip('route-viewer 저장소가 옆에 없음 — 공용 시험 파일 기대값으로 확인'); return; }
  const blockOf = t2 => { const s = t2.replace(/\r\n/g, '\n'); const i = s.indexOf('/* PASS-JUDGE nav-app-pass-v1 BEGIN'); const e = s.indexOf('/* PASS-JUDGE nav-app-pass-v1 END */'); return i >= 0 && e > i ? s.slice(i, e) : null; };
  const a = blockOf(HTML), b = blockOf(fs.readFileSync(rv, 'utf8'));
  assert.ok(a && b);
  assert.strictEqual(a, b);
});

test('경로 검증과 GPS 판정이 같은 규칙 — TMAP 경로를 그대로 따라 달린 궤적은 경로 검증과 같은 결과 (옆 도로 포함)', () => {
  const p = makePhone();
  const it = PLAN.items.find(x => x.mustPass.neighbors.length >= 5) || PLAN.items[0];
  const route = [[it.geometry[0][0] - 0.002, it.geometry[0][1]]].concat(it.geometry);
  const routeCheck = p.validateMustPass(route, it.geometry, { neighbors: it.mustPass.neighbors });
  const gps = p.passJudge(p.routeTrack(route, 300), it.geometry, { neighbors: it.mustPass.neighbors });
  assert.strictEqual(routeCheck.ok, gps.forward.passes >= 1 && gps.forward.coverage >= 0.8);
  assert.strictEqual(routeCheck.coverage, gps.forward.coverage);
});

test('우회·U턴 기준 — 짧은 구간에 긴 우회·잦은 U턴은 확정 막음, 중간 정도는 경고 · 도로 유형별 · 기준 바꾸기', () => {
  const p = makePhone();
  const geom = PLAN.items[0].geometry;
  const v = { kind: 'collect', item: { roadName: '선릉로190길', title: '선릉로190길 · 구간 #4' }, path: geom, start: geom[0], end: geom[geom.length - 1] };
  const cand = (km, u) => ({ attempt: 1, route: { totalM: km * 1000, steps: Array.from({ length: u }, () => ({ turnType: 14 })) } });
  const segKm = p.cumulativeMeters(geom).pop() / 1000;
  assert.strictEqual(p.cpRouteCheck(v, cand(segKm + 0.1, 0)).level, 'ok');
  assert.strictEqual(p.cpRouteCheck(v, cand(segKm + 2, 0)).level, 'warn');
  assert.strictEqual(p.cpRouteCheck(v, cand(segKm + 6, 0)).level, 'block');
  assert.strictEqual(p.cpRouteCheck(v, cand(segKm + 0.5, 4)).level, 'block', '366m 구간에 U턴 6회 같은 경로(실측)');
  const hw = Object.assign({}, v, { item: { roadName: '경부고속도로', title: '경부고속도로 · 구간 #2' } });
  assert.strictEqual(p.cpRouteCheck(hw, cand(segKm + 6, 0)).level, 'warn', '고속도로는 나들목 때문에 우회 기준이 넓다');
  // 기준 바꾸기 (localStorage nav3-route-limits)
  p.storage.set('nav3-route-limits', JSON.stringify({ local: { blockUturns: 9 } }));
  assert.strictEqual(p.cpRouteCheck(v, cand(segKm + 0.5, 4)).level, 'warn');
});

test('우회가 막힌 방문이 있으면 확정하지 않는다 · 반대 방향만 되는 방문은 다시 부르지 않는다 (재탐색으로만)', async () => {
  // 모든 '반대 방향' 방문은 TMAP 이 크게 돌고(U턴 5회), 정방향은 정상
  const tm = roadTmap();
  const p = makePhone({ tmap: (q, n) => {
    const r = tm(q, n);
    return r;
  } });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  await p.cpSearchAll();
  assert.ok(p.cpReadiness(p.cp).ok);
  // 한 후보에 U턴 5회를 넣어 막힘 상태를 만든다 (실측 사례와 같은 모양)
  const id = Object.keys(p.cp.cands)[1];
  p.cp.cands[id].route.steps = p.cp.cands[id].route.steps.concat(Array.from({ length: 5 }, () => ({ turnType: 14, lat: 37.5, lng: 127.0, atMeters: 1 })));
  const vis = p.cpVisitLegs(p.cp).find(x => x.legId === id);
  p.cp.cands[id].routeCheck = p.cpRouteCheck(vis, p.cp.cands[id]);
  assert.strictEqual(p.cp.cands[id].routeCheck.level, 'block');
  assert.ok(!p.cpReadiness(p.cp).ok && p.cpReadiness(p.cp).blocked.includes(id));
  assert.throws(() => p.buildPackageFromPlan(p.cp, new Date(p.clock.t)), /우회/);
  // 반대 방향만 되는 경우: 한 번 검증 실패로 끝난 방문은 전체 탐색을 다시 눌러도 부르지 않는다
  const rev = makePhone({ tmap: roadTmap({ reverse: () => true }) });
  rev.receiveCollectionPlanText(PLAN_TEXT); rev.cpApplyImport();
  await rev.cpSearchAll();
  const calls = rev.fetches.length;
  const r2 = await rev.cpSearchAll();
  assert.strictEqual(rev.fetches.length, calls, '같은 조건 재시도 없음');
  assert.strictEqual(r2.skippedRepeat.length, rev.cpVisitLegs(rev.cp).length);
  await rev.cpSearchAll(rev.cpVisitLegs(rev.cp)[0].legId, true);   // 사용자가 '재탐색'을 누르면 부른다
  assert.strictEqual(rev.fetches.length, calls + 1);
});

test('방향별 수집 — 안 되는 방향만 빼면 나머지 방향으로 확정 · 뺀 방향과 원인이 주행 결과에 남는다 (P1-2)', async () => {
  // 형상 반대 방향 요청만 거꾸로 돌려주는 TMAP (그 방향은 일방통행인 것처럼)
  const plan = JSON.parse(PLAN_TEXT);
  const tm = roadTmap();
  const p = makePhone({ tmap: (q, n) => {
    const e = [Number(q.get('endY')), Number(q.get('endX'))];
    const it = plan.items.find(x => dist(x.geometry[0], e) < 3);   // 도착이 형상 시작점 = 형상 반대 방향 방문
    if (it) return { coords: it.geometry.slice() };
    return tm(q, n);
  } });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  const r = await p.cpSearchAll();
  assert.ok(r.unverified.length > 0);
  const bad = Object.keys(p.cp.cands).filter(k => p.cp.cands[k].cause);
  assert.ok(bad.every(k => p.cp.cands[k].cause === 'direction_unreachable' && p.cp.cands[k].attempts === 1));
  const items = [...new Set(p.cpVisitLegs(p.cp).filter(v => bad.includes(v.legId)).map(v => v.item.itemId))];
  items.forEach(id => p.cpToggleSkipDir(id, 'backward'));
  assert.ok(p.cpVisitLegs(p.cp).every(v => v.direction === 'forward'));
  await p.cpSearchAll();
  assert.ok(p.cpReadiness(p.cp).ok);
  const adj = p.cpPlanAdjustments(p.cp);
  assert.ok(items.every(id => adj.skippedDirections.some(s => s.itemId === id && s.direction === 'backward' && s.cause === 'direction_unreachable' && s.segmentId)));
  const pkg = p.buildPackageFromPlan(p.cp, new Date(p.clock.t));
  const v = p.validateRoutePackage(pkg, new Date(p.clock.t));
  p.activateRoutePackage(v, { select: true, silent: true });
  drive(p, { stopAfter: 1 });
  const res = p.drFinalize('manual_stop');
  assert.ok(res.planAdjustments && res.planAdjustments.skippedDirections.length === items.length, '주행 결과에 뺀 방향·원인');
});

test('TMAP 경로 기준 예상 — 시간대가 끝난 뒤 방문·일부만 지나는 통과는 예상 수집에 넣지 않는다 · 부족량 표시 (P1-3)', async () => {
  // 첫 항목 권장 시간대를 20분으로 줄인 계획 — 방문 20회(가짜 TMAP 5분씩)는 다 들어가지 않는다
  const short = resealed(x => { x.items[0].timeWindow = { start: '07:00', end: '07:20' }; });
  const p = makePhone();
  p.receiveCollectionPlanText(JSON.stringify(short)); p.cpApplyImport();
  await p.cpSearchAll();
  const est = p.cpEstimate(p.cp);
  const e = est.items[short.items[0].itemId];
  assert.ok(est.ready);
  assert.ok(e.lateVisits > 0 && e.expectedPasses < e.plannedVisits, JSON.stringify(e));
  assert.ok(e.shortfallMinutes > 0);
  assert.match(p.renderCollectionPlanSection(), /시간대가 끝난 뒤 방문 \d+회\(수집으로 안 셈\)/);
  assert.match(p.renderCollectionPlanSection(), /예상 — 달성 아님/);
});

test('받은 계획 연결 패키지 — 보낸 쪽 결과를 믿지 않고 이 휴대폰에서 다시 검증 · 실패·정보 없음이면 주행 불가 (P2-1)', async () => {
  const { p, pkg } = await lockedPhone();
  // 정상 — 다시 검증해도 통과
  const ok = makePhone();
  assert.strictEqual(ok.receiveRoutePackageText(JSON.stringify(pkg), 'route.json'), true);
  assert.ok(ok.importPreview.planCheck.planLinked && ok.importPreview.planCheck.ok);
  assert.ok(ok.importPreview.planCheck.legs.every(l => l.sender && l.receiver && l.receiver.ok));
  // 경로 한 구간을 옆길로 바꾸고 해시를 다시 맞춘 패키지 (보낸 쪽 mustPassCheck 는 그대로 '통과')
  const forged = JSON.parse(JSON.stringify(pkg));
  const leg = forged.legs.find(l => l.legKind === 'collect');
  leg.route.coords = leg.route.coords.map(q => [Math.round((q[0] + 0.0007) * 1e6) / 1e6, q[1]]);
  delete forged.integrity; forged.integrity = { algorithm: 'SHA-256', sha256: p.routePackageHash(forged) };
  const bad = makePhone();
  assert.strictEqual(bad.receiveRoutePackageText(JSON.stringify(forged), 'route.json'), true, '형식·해시는 맞으니 미리보기는 연다');
  assert.ok(!bad.importPreview.planCheck.ok && bad.importPreview.planCheck.failed.includes(leg.legId));
  assert.strictEqual(leg.mustPassCheck.coveragePct >= 80, true, '보낸 쪽 결과는 통과라고 적혀 있다');
  // 필수 구간 정보가 빠진 패키지(예전 v4.3 초판) — 다시 검증할 수 없으니 주행 불가
  const old = JSON.parse(JSON.stringify(pkg));
  old.legs.forEach(l => { delete l.mustPass; });
  delete old.integrity; old.integrity = { algorithm: 'SHA-256', sha256: p.routePackageHash(old) };
  const o = makePhone();
  o.receiveRoutePackageText(JSON.stringify(old), 'route.json');
  assert.ok(!o.importPreview.planCheck.ok && o.importPreview.planCheck.missing.length > 0);
  // 계획 연결이 아닌 기존 확정 경로는 그대로 (호환)
  const plain = JSON.parse(JSON.stringify(pkg)); delete plain.plan;
  delete plain.integrity; plain.integrity = { algorithm: 'SHA-256', sha256: p.routePackageHash(plain) };
  const q = makePhone();
  q.receiveRoutePackageText(JSON.stringify(plain), 'route.json');
  assert.ok(q.importPreview.planCheck.ok && !q.importPreview.planCheck.planLinked);
  assert.match(extractFunction('onRouteManagerAction'), /p\.planCheck && !p\.planCheck\.ok/);
});

/* ── 실현 가능성 (2026-10-18) — 일부만 지나는 경로 · 시간대 밖 · 실패 방문만 빼기 · 구간·방향별 탐색 결과 ── */

test('③ 일부만 지나는 경로는 예상 수집에 넣지 않는다 (구간 전체 길이로 세지 않음)', async () => {
  const p = makePhone();
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  await p.cpSearchAll();
  const before = p.cpEstimate(p.cp).items[PLAN.items[0].itemId];
  // 첫 항목의 첫 방문 경로를 구간 앞 절반만 지나게 바꾼다
  const v0 = p.cpVisitLegs(p.cp).find(v => v.item.itemId === PLAN.items[0].itemId && v.kind === 'collect');
  const half = v0.path.slice(0, Math.ceil(v0.path.length / 2));
  p.cp.cands[v0.legId].route.coords = [v0.start].concat(half, [[half[half.length - 1][0] + 0.003, half[half.length - 1][1]]]);
  const after = p.cpEstimate(p.cp).items[PLAN.items[0].itemId];
  assert.ok(after.expectedPasses === before.expectedPasses - 1 && after.partials >= 1, JSON.stringify({ before, after }));
  assert.ok(after.expectedMinutes < before.expectedMinutes);
  assert.ok(['conditional', 'shortfall'].includes(p.cpItemStatus(p.cp, PLAN.items[0].itemId, p.cpEstimate(p.cp)).status));
});

test('④ 시간대가 끝난 뒤 방문이 있으면 "달성 가능"이 아니다 (조건부·목표 미달 — 근거 표시)', async () => {
  const short = resealed(x => { x.items[0].timeWindow = { start: '07:00', end: '07:20' }; });
  const p = makePhone();
  p.receiveCollectionPlanText(JSON.stringify(short)); p.cpApplyImport();
  await p.cpSearchAll();
  const st = p.cpItemStatus(p.cp, short.items[0].itemId, p.cpEstimate(p.cp));
  assert.ok(['conditional', 'shortfall'].includes(st.status), JSON.stringify(st));
  assert.ok(st.reasons.length > 0);
});

test('⑥ TMAP 실패 방문과 유효 방문이 섞인 계획 — 실패한 방문만 빼고 확정 · 유효 방문은 다시 부르지 않음 · 원인은 주행 결과로', async () => {
  const plan = JSON.parse(PLAN_TEXT);
  const bad = plan.items[1];   // 둘째 항목의 방문은 모두 TMAP 오류
  const tm = roadTmap();
  const p = makePhone({ tmap: (q, n) => {
    const e = [Number(q.get('endY')), Number(q.get('endX'))];
    if ((q.get('passList') || '') && (dist(e, bad.geometry[0]) < 3 || dist(e, bad.geometry[bad.geometry.length - 1]) < 3)) return { status: 500 };
    return tm(q, n);
  } });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  const r1 = await p.cpSearchAll();
  assert.ok(r1.failed.length > 0);
  const est = p.cpEstimate(p.cp);
  assert.strictEqual(p.cpItemStatus(p.cp, bad.itemId, est).status, 'route_failed');
  assert.ok(p.cpItemStatus(p.cp, plan.items[0].itemId, est).status !== 'route_failed', '다른 항목은 경로 탐색 실패가 아니다');
  assert.ok(p.cpDirectionChecks(p.cp).some(d => d.segmentId === bad.segmentId && d.result === 'tmap_error'));
  assert.ok(!p.cpReadiness(p.cp).ok);
  const r = p.cpDropFailedVisits(p.cp);
  assert.strictEqual(r.dropped.length, r1.failed.length);
  const calls = p.fetches.length;
  const r2 = await p.cpSearchAll();
  assert.strictEqual(p.fetches.length - calls, r.invalidated.length, '출발점이 바뀐 방문만 다시 부른다');
  assert.ok(r2.reused > 0);
  assert.ok(p.cpReadiness(p.cp).ok, '남은 유효 방문으로 확정 가능');
  const pkg = p.buildPackageFromPlan(p.cp, new Date(p.clock.t));
  assert.ok(!pkg.legs.some(l => l.planItemId === bad.itemId && l.legKind === 'collect'));
  assert.ok(pkg.legs.some(l => l.planItemId === plan.items[0].itemId));
  const adj = p.cpPlanAdjustments(p.cp);
  assert.strictEqual(adj.skippedVisits.length, r.dropped.length);
  assert.ok(adj.skippedVisits.every(s => s.itemId === bad.itemId && s.cause === 'tmap_error'));
  p.activateRoutePackage(p.validateRoutePackage(pkg, new Date(p.clock.t)), { select: true, silent: true });
  drive(p, { stopAfter: 1 });
  const res = p.drFinalize('manual_stop');
  assert.strictEqual(res.planAdjustments.skippedVisits.length, r.dropped.length);
  assert.ok(res.directionChecks.some(d => d.segmentId === bad.segmentId && d.result === 'tmap_error'));
  assert.ok(res.directionChecks.some(d => d.result === 'ok'));
});

test('구간·방향별 탐색 결과 파일 — 확정·주행하지 않아도 Route Viewer 에 보낼 수 있다 (봉인 · 비밀정보 없음)', async () => {
  const p = makePhone({ tmap: roadTmap({ reverse: () => true }) });
  p.receiveCollectionPlanText(PLAN_TEXT); p.cpApplyImport();
  await p.cpSearchAll();
  const doc = p.buildRouteCheckDoc(p.cp, new Date(p.clock.t));
  assert.strictEqual(doc.format, 'nav-app-route-check');
  const body = Object.assign({}, doc); delete body.integrity;
  assert.strictEqual(doc.integrity.sha256, crypto.createHash('sha256').update(p.c14n(body), 'utf8').digest('hex'));
  assert.ok(doc.directionChecks.length === PLAN.items.length * 2 || doc.directionChecks.length > 0);
  assert.ok(doc.directionChecks.every(d => d.result === 'direction_unreachable'), '반대로만 지나는 경로 — 모든 방향 실패로 기록');
  assert.ok(!JSON.stringify(doc).includes('SECRET-APPKEY') && !JSON.stringify(doc).includes('홍길동'));
  assert.match(p.renderCollectionPlanSection(), /관리자에게 자동으로 알렸습니다/);
  assert.match(p.renderCollectionPlanSection(), /\[경로 탐색 실패\]/);
});
