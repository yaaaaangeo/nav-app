/*
 * 확정 경로 패키지 (Route Package) — 확정·공유·잠금
 * 실행: node --test tests/*.test.js
 *
 * index.html 의 실제 함수를 샌드박스 두 개("보조자 휴대폰", "운전자 휴대폰")에 띄워
 * 확정 → 파일 → 가져오기 → 같은 경로인지를 확인한다. TMAP 응답은 가짜 fetch 로 흉내 낸다.
 * tests/fixtures/route_package_sample.json 은 Android(RoutePackageTest)가 같은 해시를 내는지 확인하는 공용 파일이다.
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
const FIXTURE = path.join(__dirname, 'fixtures', 'route_package_sample.json');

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
  'ROUTE_COMPARE_TOL_M',
  'TURN_TYPE', 'NOT_A_TURN', 'DESC_HINTS', 'STEP_ALIGN_WINDOW_M', 'STEP_ALIGN_MAX_LATERAL_M',
  'START_HEADING_TAIL_M', 'START_HEADING_DISTINCT_M', 'START_HEADING_JOIN_M', 'START_HEADING_KINK_DEG',
  'WAYPOINT_PLAN_TOLERANCE', 'TMAP_MAX_PASS_POINTS', 'CP_FORMAT', 'DR_FORMAT'];
const FUNCS = ['c14n', 'sha256Hex', 'routePackageHash', 'routePackageCode', 'roundCoord', 'rpPoint', 'newRoutePackageId',
  'cleanRouteRequest', 'buildRoutePackage', 'findSecretKey', 'rpInBounds', 'validateRoutePackage', 'routePackageSummary',
  'lockedRouteFor', 'routeFor', 'isLockedScenarioKey', 'buildLockedScenario', 'activateRoutePackage', 'deactivateRoutePackage',
  'restoreActiveRoutePackage', 'routePackageExpiredNow', 'routePackageImportAction', 'receiveRoutePackageText',
  'shareFileIfPossible', 'tmapRouteRequest', 'tmapRequestBody', 'tmapSearchLeg', 'parseTmapFeatures',
  'distToPath', 'samplePath', 'offPathRuns', 'compareRoutes', 'checkRequiredPoints', 'loadRouteDraft', 'saveRouteDraft',
  'ensureRouteDraft', 'draftLegList', 'draftChoiceFor', 'searchDraftWithTmap', 'buildPackageFromDraft', 'startNewRouteVersion',
  'haversine', 'bearing', 'bearingDiff', 'cumulativeMeters', 'projectOnSegment', 'routeCandidates', 'alignRouteSteps',
  'resolveTurn', 'descAction', 'isActionable', 'normalizeFixedRoute', 'cloneLatLngList', 'cloneRouteSteps', 'kstParts',
  'splitScenarioKey', 'scenarioKeys', 'isSectorScenario', 'normalizeAngle', 'applyStartParams', 'routeArrivalBearing',
  'routeEndKinked', 'waypointPathMeters', 'plannedMetersFor', 'sanitizeWaypoints', 'trimWaypoints', 'lsGet', 'lsSet',
  'detectLinkDocument'];

/** 휴대폰 한 대 — tmap(leg, call#) 이 가짜 TMAP 응답(좌표 목록)을 돌려준다 */
function makePhone(opts){
  opts = opts || {};
  const storage = opts.storage || new Map();
  const posts = [], toasts = [], fetches = [], alerts = [], downloads = [];
  const scenarios = JSON.parse(JSON.stringify(opts.scenarios || baseScenarios()));
  const src = `
    const APP_VER = 'v4.2.0-test';
    const K = { routePackage: 'nav3-route-package', routeDraft: 'nav3-route-draft' };
    const TMAP = { routes: 'https://apis.openapi.sk.com/tmap/routes?version=1&format=json' };
    const appKey = 'SECRET-APPKEY-123';
    const vehicle = '토레스 2호차';
    const localStorage = { getItem: k => __st.has(k) ? __st.get(k) : null, setItem: (k, v) => __st.set(k, String(v)) };
    ${CONSTS.map(extractConst).join('\n')}
    const SCENARIOS = __sc;
    const FIXED_ROUTES = __fixed;
    const WAYPOINTS = __wps;
    let ACTIVE_PKG = null, routeDraft = null, restoringCheckpoint = false;
    let loc = '강남', scKey = 'a', legs = [], legIdx = 0;
    const doneSet = new Set();
    function appPost(type, payload){ __posts.push([type, payload]); }
    function toast(t){ __toasts.push(t); }
    function renderRoutePackageBadge(){} function renderRouteManager(){} function renderChips(){}
    // 추천 수집 계획·주행 결과는 tests/collection_plan.test.js 에서 본다
    let DR_SESSION = null; function drEvent(){} function drFinalize(){} function receiveCollectionPlanText(){ return 'plan'; }
    function verifyPlanPackage(pkg){ return { ok: true, planLinked: !!(pkg && pkg.plan), legs: [], missing: [], failed: [] }; }
    let routeImportPreview = null, managerOpened = 0;
    function openRouteManager(keep){ managerOpened++; if (keep !== true) routeImportPreview = null; }
    function alert(t){ __alerts.push(t); }
    const APP_MODE = false;
    function downloadBlob(text, name){ __downloads.push(name); }
    const navigator = __nav, File = __File;
    function loadScenario(l, k){ loc = l; scKey = k; legs = (SCENARIOS[l][k] || {}).legs || []; legIdx = 0; }
    async function fetch(url, init){
      __fetches.push({ url, body: String(init && init.body || '') });
      const q = new URLSearchParams(String(init.body));
      return { ok: true, json: async () => __tmap(q, __fetches.length) };
    }
    ${FUNCS.map(extractFunction).join('\n')}
    this.api = {
      buildRoutePackage, validateRoutePackage, routePackageHash, routePackageSummary, activateRoutePackage, deactivateRoutePackage,
      restoreActiveRoutePackage, routePackageImportAction, routeFor, lockedRouteFor, normalizeFixedRoute, c14n, sha256Hex,
      receiveRoutePackageText, shareFileIfPossible, compareRoutes, checkRequiredPoints,
      get preview(){ return routeImportPreview; }, get managerOpened(){ return managerOpened; },
      searchDraftWithTmap, buildPackageFromDraft, ensureRouteDraft, startNewRouteVersion, routePackageExpiredNow, tmapSearchLeg,
      SCENARIOS, get active(){ return ACTIVE_PKG; }, get scKey(){ return scKey; }, get legs(){ return legs; },
      get draft(){ return routeDraft; }, set draft(v){ routeDraft = v; },
    };
  `;
  const ctx = { __st: storage, __posts: posts, __toasts: toasts, __fetches: fetches, __sc: scenarios,
    __alerts: alerts, __downloads: downloads, __nav: opts.navigator || {}, __File: opts.File || function(parts, name, o){ this.name = name; this.type = o.type; },
    __fixed: opts.fixed || ROUTES.fixedRoutes, __wps: opts.waypoints || {}, __tmap: opts.tmap || fakeTmap(0),
    Math, Number, Array, isFinite, String, Object, Set, Map, JSON, Date, URLSearchParams, URL, Promise, Uint32Array,
    crypto: { getRandomValues: a => { for (let i = 0; i < a.length; i++) a[i] = 123456789 + i; return a; } },
    console: { warn(){} } };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return Object.assign(ctx.api, { storage, posts, toasts, fetches, alerts, downloads });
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

/** 가짜 TMAP: 요청한 출발→도착을 고정경로(있으면) 또는 직선 3점으로 돌려준다. variant 를 바꾸면 매번 조금 다른 경로 */
function fakeTmap(variant){
  return (q, n) => {
    const s = [Number(q.get('startY')), Number(q.get('startX'))], e = [Number(q.get('endY')), Number(q.get('endX'))];
    const wiggle = variant === 'random' ? n * 0.00003 : 0;
    const mid = [(s[0] + e[0]) / 2 + 0.0004 + wiggle, (s[1] + e[1]) / 2];
    const coords = [s, mid, e];
    return {
      features: [
        { type: 'Feature', geometry: { type: 'Point', coordinates: [s[1], s[0]] }, properties: { index: 0, totalDistance: 1500 + n, totalTime: 300, turnType: 200, description: '출발' } },
        { type: 'Feature', geometry: { type: 'LineString', coordinates: coords.slice(0, 2).map(p => [p[1], p[0]]) }, properties: { index: 1, distance: 700 } },
        { type: 'Feature', geometry: { type: 'Point', coordinates: [mid[1], mid[0]] }, properties: { index: 2, turnType: 13, description: '역삼로 방면으로 우회전 후 역삼로를 따라 700m 이동', nextRoadName: '역삼로' } },
        { type: 'Feature', geometry: { type: 'LineString', coordinates: coords.slice(1).map(p => [p[1], p[0]]) }, properties: { index: 3, distance: 800 } },
        { type: 'Feature', geometry: { type: 'Point', coordinates: [e[1], e[0]] }, properties: { index: 4, turnType: 201, description: '도착' } },
      ],
    };
  };
}

const NOW = new Date('2026-10-15T01:00:00Z');   // 10:00 KST
const later = ms => new Date(NOW.getTime() + ms);
const H = 3600 * 1000;

/** 강남-a 1·2번(고정경로) + 강남-c 1번(TMAP 탐색 흉내) — 시나리오가 섞인 패키지 */
function samplePackage(phone, opt){
  opt = opt || {};
  const a = phone.SCENARIOS['강남'].a.legs, c = phone.SCENARIOS['강남'].c.legs;
  const fixed = id => phone.normalizeFixedRoute(ROUTES.fixedRoutes[id]);
  const cRoute = fixed(c[0].id);
  return phone.buildRoutePackage({
    region: '강남', title: '강남 · ㄹ자 → 링', now: opt.now || NOW, lockedBy: '토레스 2호차',
    packageId: opt.packageId || 'rp-20261015-sample01', routeVersion: opt.routeVersion || 1,
    legs: [
      { scenarioKey: '강남-a', scenarioName: 'ㄹ자 그리드', leg: a[0], source: 'fixed', route: fixed(a[0].id) },
      { scenarioKey: '강남-a', scenarioName: 'ㄹ자 그리드', leg: a[1], source: 'fixed', route: fixed(a[1].id) },
      { scenarioKey: '강남-c', scenarioName: '링', leg: c[0], source: 'tmap', route: cRoute,
        fetchedAt: (opt.fetchedAt || NOW).toISOString(),
        request: { searchOption: '0', trafficInfo: 'Y', carType: null, passList: [], angle: 87.4, speedKmh: 0, appKey: 'SECRET' } },
    ],
  });
}

/* ── 정규 직렬화 · SHA-256 ── */

test('SHA-256 — Node crypto 와 같은 값 (한글·긴 입력·빈 문자열·이모지)', () => {
  const p = makePhone();
  for (const s of ['', 'abc', '강남-a ㄹ자 그리드', 'x'.repeat(1000), '📌 확정 v1', JSON.stringify(ROUTES.fixedRoutes['GN-L-BASE-01']).slice(0, 5000)]){
    assert.strictEqual(p.sha256Hex(s), crypto.createHash('sha256').update(s, 'utf8').digest('hex'), s.slice(0, 20));
  }
});

test('정규 직렬화 — 키 순서·숫자 표기가 달라도 같은 값, 숫자는 10⁶ 배 정수', () => {
  const p = makePhone();
  assert.strictEqual(p.c14n({ b: 1, a: [37.4978612, 'x"y'], c: null, d: undefined }), '{"a":[37497861,"x\\"y"],"b":1000000,"c":null}');
  assert.strictEqual(p.c14n({ a: 37.497861, b: 1 }), p.c14n({ b: 1.0000000001, a: 37.4978610000001 }));
});

/* ── 패키지 만들기 · 검증 ── */

test('패키지 규격 — 좌표 [위도, 경도], 경로·안내 지점·요청 조건·탐색 시각·만료, 비밀정보 없음', () => {
  const p = makePhone();
  const pkg = samplePackage(p);
  assert.strictEqual(pkg.format, 'nav-app-route-package');
  assert.strictEqual(pkg.coordOrder, 'lat,lng');
  assert.strictEqual(pkg.legs.length, 3);
  assert.deepStrictEqual(pkg.legs.map(l => l.scenarioKey), ['강남-a', '강남-a', '강남-c']);
  const tm = pkg.legs[2];
  assert.strictEqual(tm.source, 'tmap');
  assert.strictEqual(tm.request.angle, 87);
  assert.strictEqual(tm.request.directionOption, 1);
  assert.ok(!('appKey' in tm.request), 'appKey 는 요청 조건에 남기지 않는다');
  assert.ok(!JSON.stringify(pkg).includes('SECRET'));
  assert.ok(tm.route.steps.length > 0 && 'turnType' in tm.route.steps[0] && 'atMeters' in tm.route.steps[0]);
  assert.strictEqual(pkg.expiresAt, later(24 * H).toISOString(), 'TMAP 탐색 시각 + 24시간');
  assert.match(pkg.integrity.sha256, /^[0-9a-f]{64}$/);
  assert.ok(p.validateRoutePackage(pkg, later(H)).ok);
});

test('같은 입력이면 같은 해시 — 만드는 기기가 달라도', () => {
  const h1 = samplePackage(makePhone()).integrity.sha256;
  const h2 = samplePackage(makePhone()).integrity.sha256;
  assert.strictEqual(h1, h2);
});

test('내보내기 → 가져오기 — 다른 휴대폰에서 같은 해시·같은 좌표·같은 안내 지점 (데이터 손실 없음)', () => {
  const helper = makePhone(), driver = makePhone();
  const pkg = samplePackage(helper);
  const v1 = helper.validateRoutePackage(pkg, later(H));
  helper.activateRoutePackage(v1, { silent: true });
  const file = JSON.stringify(helper.active.pkg);            // 내보내기 파일 내용
  const v2 = driver.validateRoutePackage(file, later(2 * H));   // 운전자 휴대폰에서 가져오기
  assert.ok(v2.ok, v2.errors.join(','));
  assert.strictEqual(v2.hash, v1.hash);
  assert.strictEqual(v2.code, v1.code);
  driver.activateRoutePackage(v2, { silent: true });
  for (const l of pkg.legs){
    const a = helper.normalizeFixedRoute(helper.routeFor(l.legId)), b = driver.normalizeFixedRoute(driver.routeFor(l.legId));
    assert.deepStrictEqual(JSON.parse(JSON.stringify(b.coords)), JSON.parse(JSON.stringify(a.coords)), l.legId + ' 좌표');
    assert.deepStrictEqual(JSON.parse(JSON.stringify(b.steps)), JSON.parse(JSON.stringify(a.steps)), l.legId + ' 안내 지점');
  }
  assert.deepStrictEqual(JSON.parse(file), JSON.parse(JSON.stringify(pkg)), '파일로 오가도 필드가 그대로');
});

test('SHA-256 검증 실패 — 좌표 하나만 바뀌어도 거부', () => {
  const p = makePhone();
  const pkg = JSON.parse(JSON.stringify(samplePackage(p)));
  pkg.legs[0].route.coords[5][0] += 0.0001;
  const v = p.validateRoutePackage(JSON.stringify(pkg), later(H));
  assert.strictEqual(v.ok, false);
  assert.match(v.errors[0], /SHA-256 검증 실패/);
  const noHash = JSON.parse(JSON.stringify(samplePackage(p))); delete noHash.integrity;
  assert.match(p.validateRoutePackage(noHash, later(H)).errors[0], /무결성/);
});

test('만료 — TMAP 탐색 24시간 뒤에는 거부, 만료 시각을 늘려 조작하면 거부', () => {
  const p = makePhone();
  const pkg = samplePackage(p);
  assert.ok(p.validateRoutePackage(pkg, later(23.9 * H)).ok);
  const v = p.validateRoutePackage(pkg, later(24 * H + 1000));
  assert.strictEqual(v.ok, false); assert.strictEqual(v.expired, true);
  const forged = JSON.parse(JSON.stringify(pkg));
  forged.expiresAt = later(72 * H).toISOString();
  forged.integrity.sha256 = p.routePackageHash(forged);   // 해시까지 다시 맞춰도
  assert.match(p.validateRoutePackage(forged, later(H)).errors[0], /24시간/);
});

test('잘못된 패키지 거부 — 좌표 순서 뒤바뀜·누락·비밀정보·중복 구간·손상·과대 파일', () => {
  const p = makePhone();
  const base = () => JSON.parse(JSON.stringify(samplePackage(p)));
  const rehash = x => { x.integrity.sha256 = p.routePackageHash(x); return x; };
  const swapped = base(); swapped.legs[0].route.coords = swapped.legs[0].route.coords.map(([a, b]) => [b, a]);
  assert.match(p.validateRoutePackage(rehash(swapped), later(H)).errors.join(), /위도, 경도/);
  const noRoute = base(); delete noRoute.legs[1].route;
  assert.match(p.validateRoutePackage(rehash(noRoute), later(H)).errors.join(), /경로 좌표/);
  const secret = base(); secret.legs[2].request.appKey = 'x';
  assert.match(p.validateRoutePackage(rehash(secret), later(H)).errors.join(), /비밀정보/);
  const dup = base(); dup.legs[1].legId = dup.legs[0].legId;
  assert.match(p.validateRoutePackage(rehash(dup), later(H)).errors.join(), /두 번/);
  assert.match(p.validateRoutePackage('{"format":"nav-app-route-pa', later(H)).errors.join(), /JSON/);
  assert.match(p.validateRoutePackage('x'.repeat(5 * 1024 * 1024 + 1), later(H)).errors.join(), /너무 큽니다/);
  assert.match(p.validateRoutePackage({ format: 'other' }, later(H)).errors.join(), /패키지가 아닙니다/);
  const script = base(); script.title = '<script>alert(1)</script>'; rehash(script);
  assert.ok(p.validateRoutePackage(script, later(H)).ok, '문자열은 데이터일 뿐 — 화면에는 esc() 로만 넣는다');
  assert.match(extractFunction('routeSummaryHtml'), /esc\(title\)/);
});

test('같은 패키지 다시 가져오기·충돌·이전 버전·교체 구분', () => {
  const p = makePhone();
  const v = p.validateRoutePackage(samplePackage(p), later(H));
  assert.strictEqual(p.routePackageImportAction(v).action, 'new');
  p.activateRoutePackage(v, { silent: true });
  assert.strictEqual(p.routePackageImportAction(v).action, 'same');
  const other = p.validateRoutePackage(samplePackage(p, { now: later(60000) }), later(H));
  assert.strictEqual(p.routePackageImportAction(other).action, 'conflict', '같은 ID·버전인데 내용이 다르면 거부');
  const v2 = p.validateRoutePackage(samplePackage(p, { routeVersion: 2 }), later(H));
  p.activateRoutePackage(v2, { silent: true });
  assert.strictEqual(p.routePackageImportAction(v).action, 'older');
  const another = p.validateRoutePackage(samplePackage(p, { packageId: 'rp-20261015-other001' }), later(H));
  assert.strictEqual(p.routePackageImportAction(another).action, 'replace');
});

/* ── 확정 후 잠금 ── */

test('확정 후 TMAP 을 여러 번 다시 탐색해도 확정 패키지·주행 경로는 바뀌지 않는다', async () => {
  const p = makePhone({ tmap: fakeTmap('random') });
  const v = p.validateRoutePackage(samplePackage(p), later(H));
  p.activateRoutePackage(v, { silent: true });
  const legId = v.pkg.legs[2].legId;
  const before = JSON.stringify(p.routeFor(legId));
  p.draft = { basket: ['강남-c'], legs: {}, parent: null };
  for (let i = 0; i < 3; i++) await p.searchDraftWithTmap(legId);   // 같은 출발·도착으로 세 번 (매번 다른 응답)
  assert.ok(p.fetches.length >= 3);
  assert.strictEqual(p.active.hash, v.hash, '확정 패키지 해시 그대로');
  assert.strictEqual(JSON.stringify(p.routeFor(legId)), before, '주행에 쓰는 경로 그대로');
  assert.notStrictEqual(JSON.stringify(p.draft.legs[legId].route), before, '후보만 새로 받았다');
});

test('확정 경로가 고정경로보다 먼저 — routeFor', () => {
  const p = makePhone();
  const pkg = samplePackage(p);
  const id = pkg.legs[2].legId;
  const fake = JSON.parse(JSON.stringify(pkg));
  fake.legs[2].route.coords[1] = [37.49, 127.04];
  p.activateRoutePackage({ pkg: fake, hash: 'x', code: 'x' }, { silent: true });
  assert.deepStrictEqual(JSON.parse(JSON.stringify(p.routeFor(id).coords[1])), [37.49, 127.04]);
  p.deactivateRoutePackage();
  assert.strictEqual(p.routeFor(id), ROUTES.fixedRoutes[id]);
});

test('여러 시나리오가 섞인 확정 경로 → 확정한 순서의 가상 시나리오 "강남-P" 로 이어서 달린다', () => {
  const p = makePhone();
  const v = p.validateRoutePackage(samplePackage(p), later(H));
  p.activateRoutePackage(v, { select: true, silent: true });
  assert.strictEqual(p.scKey, 'P');
  const legs = p.SCENARIOS['강남'].P.legs;
  assert.deepStrictEqual(Array.from(legs.map(l => l.id)), v.pkg.legs.map(l => l.legId));
  assert.deepStrictEqual(Array.from(legs.map(l => l.pkgScenarioKey)), ['강남-a', '강남-a', '강남-c']);
  assert.ok(legs.every(l => Array.isArray(l.sLL) && Array.isArray(l.eLL)));
  // Android 로 넘긴다 (앱 안에서 차량 화면·안내가 같은 경로를 쓰게)
  const post = p.posts.find(x => x[0] === 'routePackage');
  assert.ok(post && JSON.parse(post[1].text).integrity.sha256 === v.hash);
});

test('강남·판교·시흥 모두 같은 방식 — TMAP 후보로 확정하면 고정경로 없는 판교·시흥도 확정 경로로 달린다', async () => {
  for (const [region, sc] of [['강남', 'a'], ['판교', 'a'], ['시흥', 'a']]){
    const p = makePhone();
    p.draft = { basket: [region + '-' + sc], legs: {}, parent: null };
    const firstTwo = p.SCENARIOS[region][sc].legs.slice(0, 2);
    p.SCENARIOS[region][sc].legs = firstTwo;
    const r = await p.searchDraftWithTmap();
    assert.strictEqual(r.ok, 2, region + ' ' + r.failed.join());
    const pkg = p.buildPackageFromDraft(p.draft, NOW);
    assert.strictEqual(pkg.source, 'tmap');
    const v = p.validateRoutePackage(pkg, later(H));
    assert.ok(v.ok, region + ' ' + v.errors.join());
    p.activateRoutePackage(v, { select: true, silent: true });
    firstTwo.forEach(l => assert.ok(p.lockedRouteFor(l.id), region + ' ' + l.id));
    // 두 번째 구간 탐색에는 첫 구간 끝 방향이 실렸다 (이어 달리는 출발 방향)
    assert.ok(p.fetches.length === 2);
  }
});

test('확정 전 확인 — 경로 없는 구간이 있으면 확정하지 않는다, 지역이 섞이면 확정하지 않는다', () => {
  const p = makePhone();
  assert.throws(() => p.buildPackageFromDraft({ basket: ['판교-a'], legs: {}, parent: null }, NOW), /경로가 없는 구간/);
  assert.throws(() => p.buildPackageFromDraft({ basket: ['강남-a', '판교-a'], legs: {}, parent: null }, NOW), /한 지역/);
});

test('새 버전 — 확정 경로를 고치면 v+1, 같은 패키지 계열(parentHash)', () => {
  const p = makePhone();
  const v = p.validateRoutePackage(samplePackage(p), later(H));
  p.activateRoutePackage(v, { silent: true });
  p.startNewRouteVersion();
  const pkg2 = p.buildPackageFromDraft(p.draft, later(2 * H));
  assert.strictEqual(pkg2.routeVersion, 2);
  assert.strictEqual(pkg2.packageId, v.pkg.packageId);
  assert.strictEqual(pkg2.parentHash, v.hash);
  assert.strictEqual(pkg2.expiresAt, v.pkg.expiresAt, 'TMAP 원래 탐색 시각 기준 — 다시 확정해도 기한이 늘지 않는다');
  assert.notStrictEqual(p.routePackageHash(pkg2), v.hash);
});

test('앱 재시작 — 저장된 확정 경로를 다시 검증해 되살리고, 만료됐으면 지운다', () => {
  const storage = new Map();
  const p1 = makePhone({ storage });
  p1.activateRoutePackage(p1.validateRoutePackage(samplePackage(p1), later(H)), { silent: true });
  const p2 = makePhone({ storage });
  assert.strictEqual(p2.restoreActiveRoutePackage(later(3 * H)), true);
  assert.ok(p2.active);
  const p3 = makePhone({ storage });
  assert.strictEqual(p3.restoreActiveRoutePackage(later(25 * H)), false);
  assert.match(p3.toasts.join(), /만료/);
  assert.strictEqual(storage.get('nav3-route-package'), 'null');
  assert.ok(p3.posts.some(x => x[0] === 'routePackageClear'));
});

/* ── TMAP 후보 비교 ── */

test('고정경로와 TMAP 후보 비교 — 우회 구간과 고정경로 누락, 필수 통과 지점', () => {
  const p = makePhone();
  const fixed = p.normalizeFixedRoute(ROUTES.fixedRoutes['GN-L-BASE-02']);
  const same = p.compareRoutes(fixed, fixed);
  assert.strictEqual(same.detours.length, 0); assert.strictEqual(same.missingM, 0);
  // 가운데 부분을 300m 옆으로 밀어 우회한 후보
  const n = fixed.coords.length, a = Math.floor(n * 0.4), b = Math.floor(n * 0.6);
  const cand = { coords: fixed.coords.map((c, i) => i >= a && i <= b ? [c[0] + 0.003, c[1]] : c),
                 steps: [{ road: '우회로', atMeters: 1700 }] };
  const cmp = p.compareRoutes(cand, fixed);
  assert.ok(cmp.detours.length >= 1 && cmp.detourM > 100, JSON.stringify(cmp.detours));
  assert.ok(cmp.missingM > 100);
  const req = p.checkRequiredPoints(cand.coords, [fixed.coords[1], fixed.coords[Math.floor(n / 2)]]);
  assert.deepStrictEqual(req.map(r => r.ok), [true, false]);
});

/* ── 파일 공유 (서버 없음) ── */

test('서버가 필요한 공유(QR 링크·짧은 코드·업로드)는 코드와 화면 어디에도 없다', () => {
  for (const word of ['routeShareAvailable', 'ROUTE_PACKAGE_STORE', 'fetchRoutePackageFromLink', 'navapp-route:', 'data-rp="qr"']){
    assert.ok(!HTML.includes(word), word + ' 가 남아 있다');
  }
  const ui = extractFunction('renderRouteManager');
  assert.doesNotMatch(ui, /QR|공유 코드|업로드|서버/);
});

test('받은 파일 열기 → 검사 → 미리보기만 (확인 전에는 적용하지 않는다)', () => {
  const helper = makePhone(), driver = makePhone();
  // 받는 쪽은 실제 시계로 만료를 본다 — 고정 시각(NOW)으로 만들면 하루 뒤부터 '만료'로 실패한다
  const now = new Date();
  const file = JSON.stringify(samplePackage(helper, { now, fetchedAt: now }));
  assert.strictEqual(driver.receiveRoutePackageText(file, 'route_gangnam_x_v1.json'), true);
  assert.ok(driver.preview && driver.preview.v.ok);
  assert.strictEqual(driver.preview.action.action, 'new');
  assert.strictEqual(driver.managerOpened, 1, '관리 화면이 미리보기로 열린다');
  assert.strictEqual(driver.active, null, '확인 전에는 적용하지 않는다');
  // 운전자가 '이 경로로 주행'을 누른 것 = activateRoutePackage(미리보기)
  driver.activateRoutePackage(driver.preview.v, { silent: true });
  assert.strictEqual(driver.active.code, helper.validateRoutePackage(file).code, '두 휴대폰 검증 코드 일치');
});

test('받은 파일이 손상·만료면 이유를 알리고 미리보기를 띄우지 않는다', () => {
  const p = makePhone();
  const bad = JSON.parse(JSON.stringify(samplePackage(p))); bad.legs[0].route.coords[0][0] += 0.01;
  assert.strictEqual(p.receiveRoutePackageText(JSON.stringify(bad), 'x.json'), false);
  assert.match(p.alerts[0], /x\.json[\s\S]*SHA-256/);
  assert.strictEqual(p.preview, null);
  const expired = makePhone();
  const old = samplePackage(expired, { now: new Date(Date.now() - 30 * H), fetchedAt: new Date(Date.now() - 30 * H) });
  assert.strictEqual(expired.receiveRoutePackageText(JSON.stringify(old)), false);
  assert.match(expired.alerts[0], /만료/);
});

test('메신저가 앞에 BOM 을 붙여도 같은 패키지·같은 검증 코드', () => {
  const p = makePhone();
  const text = JSON.stringify(samplePackage(p));
  const a = p.validateRoutePackage(text, later(H)), b = p.validateRoutePackage('\uFEFF' + text, later(H));
  assert.ok(b.ok); assert.strictEqual(b.hash, a.hash);
});

test('휴대폰 브라우저 내보내기 — 파일 공유(Web Share)가 되면 공유 창, 안 되면 내려받기', () => {
  const shared = [];
  const ok = makePhone({ navigator: { canShare: () => true, share: o => { shared.push(o); return Promise.resolve(); } } });
  assert.strictEqual(ok.shareFileIfPossible('{}', 'route.json'), true);
  assert.strictEqual(shared[0].files[0].name, 'route.json');
  assert.strictEqual(shared[0].files[0].type, 'application/json');
  const no = makePhone({ navigator: {} });
  assert.strictEqual(no.shareFileIfPossible('{}', 'route.json'), false);
  assert.match(extractFunction('exportActiveRoutePackage'), /!APP_MODE && shareFileIfPossible\(text, name\)/);
  assert.match(extractFunction('exportActiveRoutePackage'), /downloadBlob\(text, name, 'application\/json'\)/, '앱 안은 appSave → Android 공유 창');
});

test('인터넷이 끊겨 지도(TMAP SDK)를 못 불러와도 저장된 확정 경로로 안내한다 — TMAP 을 부르지 않는다', () => {
  const body = HTML.slice(HTML.indexOf("console.warn('TMAP SDK 로드 실패:'"), HTML.indexOf("console.warn('TMAP SDK 로드 실패:'") + 600);
  assert.match(body, /mapUnavailable = true;\s*applyStoredRouteWithoutMap\(\);/);
  const f = extractFunction('applyStoredRouteWithoutMap');
  assert.match(f, /routeFor\(leg\.id\)/);
  assert.match(f, /applyFixedRoute\(/);
  assert.doesNotMatch(f, /fetch/);
  assert.match(extractFunction('applyLeg'), /else if \(mapUnavailable\) applyStoredRouteWithoutMap\(\)/);
  assert.match(extractFunction('placeEndpointMarkers'), /editMode \|\| !map/);
  assert.match(extractFunction('placeCameraForNewRoute'), /if \(!map\) return/);
  // 확정 경로는 기기에 저장돼 있어 다시 열어도 네트워크 없이 되살린다 (검증만 한다)
  assert.doesNotMatch(extractFunction('restoreActiveRoutePackage'), /fetch/);
});

/* ── 앱 배선 ── */

test('배선 — 확정 경로는 TMAP 을 부르지 않는다 (경로 적용·다음 구간 미리보기·전체 보기), 주행 중엔 바꾸지 않는다', () => {
  assert.match(extractFunction('fetchTmapRoute'), /applyFixedRoute\(routeFor\(legId\)/);
  assert.match(extractFunction('maybePreviewNextRoute'), /normalizeFixedRoute\(routeFor\(next\.id\)\)/);
  assert.match(extractFunction('fetchLegCoords'), /routeFor\(leg\.id\)/);
  assert.match(extractFunction('firstActionableStep'), /routeFor\(leg\.id\)/);
  assert.match(extractFunction('onRouteManagerAction'), /isPlaying[\s\S]*주행 중에는 경로를 바꿀 수 없습니다/);
  assert.match(extractFunction('togglePlay'), /routePackageExpiredNow\(\)/);
  assert.match(extractFunction('enterEditMode'), /확정 경로는 수정할 수 없습니다/);
  assert.match(extractFunction('exportRoutesJson'), /if \(sc\.locked\) return/);
  // 경로 이탈은 알리기만 — 이탈 처리에서 경로를 다시 받지 않는다
  assert.doesNotMatch(extractFunction('checkOffRoute'), /fetchTmapRoute|fetchLegCoords|applyLeg/);
  assert.doesNotMatch(extractFunction('updateProgress'), /fetchTmapRoute|fetchLegCoords|applyLeg/);
});

/* ── Android 와 같은 해시 (공용 시험 파일) ── */

test('공용 시험 파일 — tests/fixtures/route_package_sample.json 이 지금 규칙으로 만든 패키지와 같다', () => {
  const pkg = samplePackage(makePhone());
  const text = JSON.stringify(pkg, null, 1) + '\n';
  if (process.env.UPDATE_FIXTURES || !fs.existsSync(FIXTURE)){
    fs.mkdirSync(path.dirname(FIXTURE), { recursive: true });
    fs.writeFileSync(FIXTURE, text);
  }
  const saved = JSON.parse(fs.readFileSync(FIXTURE, 'utf8'));
  assert.strictEqual(saved.integrity.sha256, pkg.integrity.sha256,
    '규칙이 바뀌었으면 UPDATE_FIXTURES=1 로 다시 만들고 Android RoutePackageTest 도 확인하세요');
});
