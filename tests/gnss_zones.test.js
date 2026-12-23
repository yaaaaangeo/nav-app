/*
 * GNSS 수신 불량 예상 구역 — 판정·알림·주행기록 열
 * 실행: node --test tests/*.test.js
 *
 * index.html 안의 실제 함수를 잘라 와서 가짜 시계·가짜 저장소 위에서 돌린다.
 * 확인하는 것: 접근·진입·이탈, 정차, 경계 흔들림, 재진입, 구역 겹침, 옆 도로·반대 방향·교차,
 *             GPS 중단·복구, 기존 기록 내보내기 호환(XLSX·CSV 동일).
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

const CONSTS = ['GNSS_ZONE_TYPES', 'GZ_FIX_MAX_AGE_MS', 'GZ_MAX_ACC_M', 'GZ_ENTER_COUNT', 'GZ_EXIT_MARGIN_M',
  'GZ_EXIT_COUNT', 'GZ_REARM_M', 'GZ_APPROACH_M', 'GZ_ROUTE_MAX_OFFSET_M', 'GZ_ROUTE_STEP_M',
  'GZ_ROUTE_MIN_OVERLAP_M', 'GZ_ALIGN_DEG', 'GZ_LAST_PREFIX', 'GPS_STALE_MS', 'GNSS_LOG_HEADERS', 'POS_SRC_LABELS'];
const FUNCS = ['haversine', 'bearing', 'bearingDiff', 'pointInPolygon', 'newGnssZoneState', 'gnssZoneTypeKey',
  'normalizeGnssZone', 'buildGnssZones', 'gzXY', 'gzSegDist', 'gzBboxDist', 'gnssZoneMetrics',
  'gnssZoneAligned', 'gnssZonesAheadOnRoute', 'stepGnssZones', 'gnssZoneLogFields', 'gnssZoneAlertText',
  'gnssRouteAheadUsable', 'updateGnssZones', 'takeGnssZoneLogFields', 'newTripEntryId', 'logGpsEventEntry',
  'logGpsSnapshot', 'positionSourceFields', 'gnssLogCols', 'posSrcCols', 'downloadTodayLog'];

/* 북쪽으로 곧게 뻗은 길: 위도 0.0001° ≈ 11.1 m */
const N = (i, dx = 0) => [37.5000 + i * 0.0001, 127.0000 + dx * 0.0000113];   // dx: 동쪽 m (≈)

function makeApp(opts = {}){
  const app = { now: 1_000_000, entries: [], spoken: [], toasts: [], banners: [], downloads: [], sheets: [] };
  const src = `
    // 브라우저에서 연 경우와 같게 — Android 앱 연결(NavApp)이 없다
    const APP_MODE = false; let appEchoOff = false; function appPost(){} function appPostSelection(){} function appSave(){} function textToBase64(){ return ''; }
    ${CONSTS.map(extractConst).join('\n')}
    const Date = (() => {
      const Real = globalThis.__RealDate;
      return class FakeDate extends Real {
        constructor(...a){ super(...(a.length ? a : [__app.now])); }
        static now(){ return __app.now; }
      };
    })();
    let gzZones = [], gzLoadOk = true, gzState = newGnssZoneState(), gzPendingEvents = [];
    let periodicLogTimer = 1, lastLogAt = 0, staleWarned = false, lastTripIdMs = 0;
    let lastPos = null, lastFixAt = 0, lastAccuracy = null, lastSpeedMs = 0, fixSource = 'browser', fixQuality = '';
    let isPlaying = false, routeCoords = [], routeCum = [], progressInit = false, progressIdx = 0, offRouteCount = 0;
    let legs = [], legIdx = 0, vehicle = '토레스 1호차', user = '양은규', _cachedWeather = '맑음';
    function nearestIndex(){} nearestIndex.lastDistance = null;
    function currentSector(){ return null; }
    function announceGnssZones(a){ __app.banners.push(gnssZoneAlertText(a)); }
    function toast(m){ __app.toasts.push(m); }
    function setGpsBadge(){}
    function renderLogCount(){}
    async function addTripEntry(e){ __app.entries.push(e); }
    async function getTripEntriesByDate(){ return __app.stored || __app.entries; }
    async function getAllTripEntries(){ return __app.stored || __app.entries; }
    async function confirmAndDeleteExportedTrip(){}
    async function fetchWeather(){ return '맑음'; }
    function classifyRoadType(){ return '일반'; }
    function getTimeOfDay(){ return '주간'; }
    function getLocationLabel(){ return '강남'; }
    function todayKey(){ return '2026-10-06'; }
    const IN_KAKAO = false;
    function tripLogFileName(ext){ return '1호차_20261006_주행기록.' + ext; }
    function nowHM(d){ return new Date(d).toISOString().slice(11, 19); }
    function alert(){}
    const sessionStorage = { getItem(){ return '09:00:00'; } };
    function downloadBlob(text, name){ __app.downloads.push({ text, name }); }
    ${opts.noXlsx
      // 엑셀 라이브러리를 받지 못한 경우(인터넷 없음) — 내보낼 때 받아 보고 실패하면 CSV
      ? `const XLSX_LOAD_TIMEOUT_MS = 0; function setTimeout(f){ f(); } function loadXlsx(){ __app.xlsxTried = true; return Promise.resolve(null); }`
      : `const XLSX = {
      utils: { aoa_to_sheet(aoa){ __app.sheets.push(aoa); return {}; }, book_new(){ return {}; }, book_append_sheet(){} },
      writeFile(){},
    };`}
    ${FUNCS.map(extractFunction).join('\n')}
    __app.api = {
      setZones(list){ const r = buildGnssZones(list, []); gzZones = r.zones; return r; },
      state(){ return gzState; },
      fix(pt, { acc = 5, course = null, dt = 1000 } = {}){
        __app.now += dt;
        lastPos = pt; lastFixAt = __app.now; lastAccuracy = acc;
        updateGnssZones(pt[0], pt[1], acc, course);
      },
      tick(dt){ __app.now += dt; },
      log(){ return logGpsSnapshot(); },
      route(coords, idx = 0, offset = 0){
        routeCoords = coords; routeCum = [0];
        for (let i = 1; i < coords.length; i++)
          routeCum.push(routeCum[i-1] + haversine(coords[i-1][0], coords[i-1][1], coords[i][0], coords[i][1]));
        isPlaying = true; progressInit = true; progressIdx = idx; nearestIndex.lastDistance = offset;
      },
      setProgress(idx){ progressIdx = idx; },
      setOffRoute(n){ offRouteCount = n; },
      setLoadOk(v){ gzLoadOk = v; },
      download: downloadTodayLog,
      fields(){ return takeGnssZoneLogFields(false); },
      fn: { normalizeGnssZone, buildGnssZones, gnssZonesAheadOnRoute, gnssZoneLogFields, gnssLogCols, gnssZoneAlertText },
    };
  `;
  vm.runInNewContext(src, { __app: app, __RealDate: Date, console, Math, Object, Array, Set, Map, Number, String, isFinite, JSON });
  return app;
}

const plain = v => JSON.parse(JSON.stringify(v));
const TUNNEL = { id: 'GZ-T1', name: '시험 터널', type: 'tunnel', path: [N(50), N(80)], halfWidthM: 10, basis: '시험' };
const CANYON = { id: 'GZ-C1', name: '시험 도심', type: 'urban_canyon',
  polygon: [N(60, -60), N(60, 60), N(100, 60), N(100, -60)], basis: '시험' };
const evs = app => app.entries.map(e => e.gzEvent).filter(Boolean);

/* ── 등록 데이터 검사 ── */
test('등록: 필수 항목(ID·이름·유형·근거·경계)이 빠지면 건너뛰고 사유를 남긴다', () => {
  const app = makeApp();
  const { buildGnssZones } = app.api.fn;
  const r = buildGnssZones([
    TUNNEL,
    { ...TUNNEL, id: 'X1', basis: '' },
    { ...TUNNEL, id: 'X2', type: '고가' },
    { ...TUNNEL, id: 'X3', halfWidthM: 0 },
    { id: 'X4', name: 'a', type: '터널', basis: 'b' },
    { ...TUNNEL, id: 'X5', path: [[127.0, 37.5], [127.1, 37.5]] },   // 위도·경도 뒤바뀜
    { ...TUNNEL, id: 'X6', enabled: false },
  ], [{ ...TUNNEL, name: '기기 중복' }, { ...CANYON, type: '도심 협곡' }]);
  assert.deepStrictEqual(plain(r.zones.map(z => [z.id, z.source, z.typeLabel])),
    [['GZ-C1', 'device', '도심 협곡'], ['GZ-T1', 'file', '터널']]);
  assert.strictEqual(r.errors.length, 6);   // X1~X5 + 기기 쪽 중복 ID (X6 은 꺼 둔 것이라 오류 아님)
  assert.ok(r.errors.some(e => e.includes('중복 ID')));
});

test('배포 파일 gnss_zones.json 은 임의 구역 없이 빈 목록으로 시작하고 형식이 맞다', () => {
  const d = JSON.parse(fs.readFileSync(path.join(ROOT, 'gnss_zones.json'), 'utf8'));
  assert.ok(Array.isArray(d.zones));
  assert.strictEqual(d.zones.length, 0);
});

/* ── 자유주행(경로 없음): 진입·이탈 ── */
test('자유주행: 접근 알림 없이 진입 때 한 번 알리고, ENTER·EXIT 는 각각 한 행에만 남는다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  for (let i = 30; i <= 100; i += 2){ app.api.fix(N(i), { course: 0 }); await app.api.log(); }
  assert.deepStrictEqual(evs(app), ['ENTER(GZ-T1)', 'EXIT(GZ-T1)']);
  assert.strictEqual(app.banners.length, 1);
  assert.match(app.banners[0], /^터널 예상 구간에 진입했습니다\. 수집 담당자는 SPAN\/INS 상태를 확인해주세요\.$/);
  const inside = app.entries.filter(e => e.gzStatus === '예상 구역');
  assert.ok(inside.length >= 10, '구역 안에 있는 동안 매 행에 구역 정보가 남는다');
  inside.forEach(e => { assert.strictEqual(e.gzId, 'GZ-T1'); assert.strictEqual(e.gzType, '터널'); assert.strictEqual(e.gzName, '시험 터널'); });
  const enterRow = app.entries.findIndex(e => e.gzEvent === 'ENTER(GZ-T1)');
  assert.strictEqual(app.entries[enterRow + 1].gzEvent, '', '이벤트는 일어난 행에만 한 번');
});

test('정차: 구역 안·경계 근처에 서 있어도 알림·이벤트가 반복되지 않는다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  for (let i = 40; i <= 52; i += 2){ app.api.fix(N(i), { course: 0 }); await app.api.log(); }
  for (let k = 0; k < 120; k++){ app.api.fix(N(52), { course: null }); await app.api.log(); }   // 2분 정차
  assert.deepStrictEqual(evs(app), ['ENTER(GZ-T1)']);
  assert.strictEqual(app.banners.length, 1);
});

test('경계 흔들림: 경계를 사이에 두고 ±15m 로 튀어도 ENTER/EXIT 가 한 번씩만', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  app.api.fix(N(60)); app.api.fix(N(60)); await app.api.log();   // 진입 확정
  for (let k = 0; k < 60; k++){
    app.api.fix(N(60, k % 2 ? 5 : 25));   // 폭 10m 경계: 안(5m) ↔ 밖 15m (EXIT 여유 20m 미만)
    await app.api.log();
  }
  assert.deepStrictEqual(evs(app), ['ENTER(GZ-T1)']);
  // 경계 밖에서 서성이다 2회 연속 안으로 들어오지 않으면 ENTER 도 없다
  const b = makeApp();
  b.api.setZones([TUNNEL]);
  for (let k = 0; k < 60; k++){ b.api.fix(N(60, k % 2 ? 5 : 25)); await b.api.log(); }
  assert.deepStrictEqual(evs(b), []);
});

test('재진입: 충분히(300m) 멀어진 뒤 다시 오면 다시 알리고, 바로 되돌아오면 이벤트만 남긴다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  const pass = async (from, to, step) => { for (let i = from; step > 0 ? i <= to : i >= to; i += step){ app.api.fix(N(i)); await app.api.log(); } };
  await pass(40, 90, 2);     // 진입 → 이탈 (출구 너머 10칸 ≈ 111m)
  await pass(90, 70, -2);    // 300m 안에서 되돌아와 재진입 → 알림 없음
  assert.strictEqual(app.banners.length, 1);
  await pass(70, 120, 2);    // 이탈
  await pass(120, 115, -1);  // 출구에서 ≈ 390m → 다시 알릴 수 있는 상태
  await pass(115, 75, -2);   // 재접근·재진입 → 다시 알림
  assert.strictEqual(app.banners.length, 2);
  assert.deepStrictEqual(evs(app), ['ENTER(GZ-T1)', 'EXIT(GZ-T1)', 'ENTER(GZ-T1)', 'EXIT(GZ-T1)', 'ENTER(GZ-T1)']);
});

test('구역 겹침: 겹친 구간은 ID 순으로 같은 순서로 남고, 이벤트는 일어난 순서대로 ID 와 함께', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL, CANYON]);
  for (let i = 40; i <= 110; i += 2){ app.api.fix(N(i)); await app.api.log(); }
  const both = app.entries.filter(e => e.gzId.includes('|'));
  assert.ok(both.length > 0);
  both.forEach(e => {
    assert.strictEqual(e.gzId, 'GZ-C1 | GZ-T1');
    assert.strictEqual(e.gzType, '도심 협곡 | 터널');
    assert.strictEqual(e.gzName, '시험 도심 | 시험 터널');
    assert.strictEqual(e.gzStatus, '예상 구역');
  });
  assert.deepStrictEqual(evs(app), ['ENTER(GZ-T1)', 'ENTER(GZ-C1)', 'EXIT(GZ-T1)', 'EXIT(GZ-C1)']);
  // 같은 측위에서 두 구역 이벤트가 겹치면 한 칸에 일어난 순서대로
  const { gnssZoneLogFields } = app.api.fn;
  const z = id => ({ id, typeLabel: '터널', name: id });
  const f = gnssZoneLogFields([], { zones: {} }, true, 1000, 5, 1500,
                              [{ ev: 'EXIT', zone: z('B') }, { ev: 'ENTER', zone: z('A') }]);
  assert.strictEqual(f.gzEvent, 'EXIT(B) | ENTER(A)');
});

test('도로 구간형: 구역을 가로지르는 도로(직각 통과)는 진입으로 보지 않는다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  for (let dx = -60; dx <= 60; dx += 4){ app.api.fix(N(65, dx), { course: 90 }); await app.api.log(); }
  assert.deepStrictEqual(evs(app), []);
  assert.strictEqual(app.banners.length, 0);
});

test('direction=forward: 반대 방향으로 달리면 진입으로 보지 않는다', async () => {
  const app = makeApp();
  app.api.setZones([{ ...TUNNEL, direction: 'forward' }]);
  for (let i = 100; i >= 30; i -= 2){ app.api.fix(N(i), { course: 180 }); await app.api.log(); }
  assert.deepStrictEqual(evs(app), []);
});

/* ── 경로 안내 중: 경로 기준 전방 접근 ── */
const ROUTE = Array.from({ length: 121 }, (_, i) => N(i));

test('경로 안내: 경로를 따라 500m 안에 구역이 시작되면 APPROACH 한 번, 진입 때는 다시 알리지 않는다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  app.api.route(ROUTE, 0, 3);
  for (let i = 0; i <= 90; i += 2){
    app.api.setProgress(i);
    app.api.fix(N(i), { course: 0 });
    await app.api.log();
  }
  assert.deepStrictEqual(evs(app), ['APPROACH(GZ-T1)', 'ENTER(GZ-T1)', 'EXIT(GZ-T1)']);
  assert.strictEqual(app.banners.length, 1);
  assert.strictEqual(app.banners[0], '전방 터널 예상 구간입니다. 수집 담당자는 SPAN/INS 상태를 확인해주세요.');
  // 접근 알림은 구역 시작(≈555m 지점)까지 500m 안쪽에 들어온 첫 측위에서 나온다 (i=6 → 남은 ≈489m)
  const approachAt = app.entries.findIndex(e => e.gzEvent === 'APPROACH(GZ-T1)');
  assert.strictEqual(approachAt * 2, 6);
  assert.strictEqual(app.entries[approachAt].gzStatus, '등록 구역 밖');
});

test('경로 안내: 옆 도로(나란히 40m)·반대 방향 전용 구역·가로지르는 구역은 접근 알림이 없다', () => {
  const app = makeApp();
  const { gnssZonesAheadOnRoute, buildGnssZones } = app.api.fn;
  const cum = [0];
  for (let i = 1; i < ROUTE.length; i++) cum.push(cum[i - 1] + 11.12);
  const zones = buildGnssZones([
    { id: 'SIDE', name: '옆 지하차도', type: 'underpass', path: [N(30, 40), N(60, 40)], halfWidthM: 10, basis: '시험' },
    { id: 'OPP', name: '반대 방향 지하차도', type: 'underpass', path: [N(60), N(30)], halfWidthM: 10, direction: 'forward', basis: '시험' },
    { id: 'CROSS', name: '가로지르는 터널', type: 'tunnel', path: [N(40, -80), N(40, 80)], halfWidthM: 10, basis: '시험' },
    { id: 'ON', name: '경로상 터널', type: 'tunnel', path: [N(30), N(60)], halfWidthM: 10, basis: '시험' },
  ], []).zones;
  const ahead = gnssZonesAheadOnRoute(zones, ROUTE, cum, 0, 500);
  assert.deepStrictEqual(plain(ahead.map(a => a.zone.id)), ['ON']);
  assert.ok(Math.abs(ahead[0].distM - 30 * 11.12) < 15);
  // 500m 밖에서 시작하는 구역은 아직 아니다
  assert.deepStrictEqual(plain(gnssZonesAheadOnRoute(zones, ROUTE, cum, 0, 300).map(a => a.zone.id)), []);
});

test('경로 안내: 경로에서 벗어나 있거나(40m 초과) 이탈 중이면 경로 기준 접근을 하지 않고 진입 때 알린다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  app.api.route(ROUTE, 0, 3);
  app.api.setOffRoute(3);
  for (let i = 0; i <= 70; i += 2){ app.api.setProgress(i); app.api.fix(N(i)); await app.api.log(); }
  assert.deepStrictEqual(evs(app), ['ENTER(GZ-T1)']);
  assert.match(app.banners[0], /진입했습니다/);
});

/* ── GPS 끊김 ── */
test('부정확하거나 오래된 측위로는 진입·이탈을 확정하지 않는다', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  for (let i = 40; i <= 70; i += 2) app.api.fix(N(i), { acc: 80 });
  const st = app.api.state().zones['GZ-T1'];
  assert.ok(!st || !st.inside, '정확도 80m 측위로는 진입을 확정하지 않는다');
  await app.api.log();
  assert.strictEqual(app.entries[0].gzStatus, '판정 불가');
  assert.strictEqual(app.entries[0].gpsAccM, '80.0');
  // 진입 확정 뒤, 밖으로 튄 부정확한 측위가 이어져도 이탈을 확정하지 않는다
  app.api.fix(N(60)); app.api.fix(N(60));
  assert.strictEqual(app.api.state().zones['GZ-T1'].inside, true);
  for (let k = 0; k < 10; k++) app.api.fix(N(60, 80), { acc: 120 });
  assert.strictEqual(app.api.state().zones['GZ-T1'].inside, true);
});

test('GPS 중단·복구: 중단·복구 행이 한 번씩, 중단 중 좌표 없음, 마지막 확인 구역은 구분 표시', async () => {
  const app = makeApp();
  app.api.setZones([TUNNEL]);
  for (let i = 40; i <= 60; i += 2){ app.api.fix(N(i)); await app.api.log(); }   // 터널 안
  const before = app.entries.length;
  // 6~30초: 좌표 행은 남지만(기존 동작) 구역은 '판정 불가 · (마지막 확인)'
  app.api.tick(6000); await app.api.log();
  const unsure = app.entries[app.entries.length - 1];
  assert.strictEqual(unsure.type, 'gps');
  assert.strictEqual(unsure.gzStatus, '판정 불가');
  assert.strictEqual(unsure.gzId, '(마지막 확인) GZ-T1');
  assert.strictEqual(unsure.fixAgeS, '6.0');
  // 30초 넘게 끊김 → 중단 행 한 번, 그 뒤로는 행 없음
  for (let k = 0; k < 60; k++){ app.api.tick(1000); await app.api.log(); }
  const lost = app.entries.filter(e => e.type === 'gps-lost');
  assert.strictEqual(lost.length, 1);
  assert.strictEqual(lost[0].pos, undefined, '중단 행에 오래된 좌표를 넣지 않는다');
  assert.strictEqual(lost[0].gzStatus, '판정 불가');
  assert.strictEqual(lost[0].gzId, '(마지막 확인) GZ-T1');
  const gpsAfterLost = app.entries.slice(app.entries.indexOf(lost[0])).filter(e => e.type === 'gps');
  assert.strictEqual(gpsAfterLost.length, 0);
  // 복구: 터널 밖(출구 너머)에서 측위 → 복구 행 한 번 + 이어서 좌표 행
  app.api.fix(N(100)); await app.api.log();
  const restored = app.entries.filter(e => e.type === 'gps-restored');
  assert.strictEqual(restored.length, 1);
  const last = app.entries[app.entries.length - 1];
  assert.strictEqual(last.type, 'gps');
  assert.ok(restored[0]._id < last._id, '복구 행이 좌표 행보다 앞에 정렬된다');
  // 끊기기 전 '안' 판정은 재확인 전까지 현재 위치로 쓰지 않는다
  assert.strictEqual(last.gzStatus, '판정 불가');
  assert.strictEqual(last.gzId, '(마지막 확인) GZ-T1');
  for (let k = 0; k < 3; k++){ app.api.fix(N(100)); await app.api.log(); }
  const tail = app.entries[app.entries.length - 1];
  assert.strictEqual(tail.gzStatus, '등록 구역 밖');
  assert.ok(evs(app).includes('EXIT(GZ-T1)'));
  assert.ok(before > 0);
});

test('구역 파일을 못 읽었으면 "등록 구역 밖"이라 하지 않고 판정 불가', async () => {
  const app = makeApp();
  app.api.setLoadOk(false);
  app.api.fix(N(0)); await app.api.log();
  assert.strictEqual(app.entries[0].gzStatus, '판정 불가');
});

/* ── 내보내기 ── */
function oldAndNewRows(){
  return [
    { _id: '1', type: 'gps', date: '2026-10-06', time: '08:00:00', pos: '37.50000, 127.00000', roadType: '일반',
      weather: '맑음', timeOfDay: '주간', place: '강남', trafficDensity: '보통', speedKmh: '30.0' },   // 열 추가 전 기록
    { _id: '2', type: 'logout', date: '2026-10-06', time: '08:00:05', place: '강남' },
    { _id: '3', type: 'gps', date: '2026-10-06', time: '09:00:00', pos: '37.50600, 127.00000', roadType: '일반',
      weather: '맑음', timeOfDay: '주간', place: '강남', trafficDensity: '보통', speedKmh: '40.0',
      gzStatus: '예상 구역', gzType: '터널', gzId: 'GZ-T1', gzName: '시험 터널', gzEvent: 'ENTER(GZ-T1)', gpsAccM: '4.0', fixAgeS: '0.3',
      posSrc: '정밀 GNSS', gnssQ: 'RTK 고정' },
    { _id: '3b', type: 'gps', date: '2026-10-06', time: '09:00:01', pos: '37.50601, 127.00000', speedKmh: '40.0',
      gzStatus: '예상 구역', gzType: '터널', gzId: 'GZ-T1', gzName: '시험 터널', gzEvent: '', gpsAccM: '6.0', fixAgeS: '0.2',
      posSrc: '태블릿 GPS (정밀 아님)', gnssQ: '' },
    { _id: '4', type: 'gps-lost', date: '2026-10-06', time: '09:01:00',
      gzStatus: '판정 불가', gzType: '(마지막 확인) 터널', gzId: '(마지막 확인) GZ-T1', gzName: '(마지막 확인) 시험 터널', gzEvent: '', gpsAccM: '4.0', fixAgeS: '31.0' },
  ];
}

test('내보내기: 기본 9개 열(교통밀도 열 없음 — 카카오 실시간 교통으로 대신) 뒤에 7개 열 + 위치 출처 2개 열. 옛 기록은 미기록, 다시 판정하지 않는다', async () => {
  const app = makeApp();
  app.api.setZones([{ ...TUNNEL, path: [N(0), N(80)] }]);   // 지금 구역이면 옛 행(37.5,127)도 '안'이지만 다시 판정하면 안 된다
  app.stored = oldAndNewRows();
  await app.api.download();
  const aoa = plain(app.sheets[0]);
  assert.deepStrictEqual(aoa[2], ['번호','날짜','시각','GPS위치','도로종류','날씨','시간대','장소','차량속도(km/h)',
    'GNSS 수신 불량 예상 구역 여부','예상 구역 유형','예상 구역 ID','예상 구역명','구역 이벤트','휴대폰 GPS 정확도(m)','마지막 측위 경과시간(s)','위치 출처','정밀 GNSS 품질']);
  assert.deepStrictEqual(aoa[3], [1,'2026-10-06','08:00:00','37.50000, 127.00000','일반','맑음','주간','강남','30.0',
    '미기록','','','','','','','미기록','']);
  assert.deepStrictEqual(aoa[4].slice(9), ['','','','','','','','','']);
  assert.deepStrictEqual(aoa[5].slice(9), ['예상 구역','터널','GZ-T1','시험 터널','ENTER(GZ-T1)','4.0','0.3','정밀 GNSS','RTK 고정']);
  // 정밀 GNSS 가 끊겨 태블릿 GPS 로 기록한 행 — 정밀 아님이 남는다
  assert.deepStrictEqual(aoa[6].slice(16), ['태블릿 GPS (정밀 아님)','']);
  assert.deepStrictEqual(aoa[7], [5,'2026-10-06','09:01:00','—','—','—','—','GPS 기록 중단','—',
    '판정 불가','(마지막 확인) 터널','(마지막 확인) GZ-T1','(마지막 확인) 시험 터널','','4.0','31.0','','']);
  aoa.slice(3).forEach(r => assert.strictEqual(r.length, 18));
});

test('내보내기: 지금 차량 기록만 — 다른 차량으로 쌓인 기록은 넣지 않고, 차량이 없는 예전 기록은 넣는다', async () => {
  const app = makeApp();   // 지금 차량: 토레스 1호차
  const rows = oldAndNewRows();
  rows[0].vehicle = '토레스 1호차';
  rows[2].vehicle = '아이오닉 1호차';   // 다른 차량 — 빠져야 한다
  app.stored = rows;
  await app.api.download();
  const aoa = plain(app.sheets[0]);
  assert.deepStrictEqual(aoa[0].slice(0, 2), ['차량', '토레스 1호차']);
  assert.deepStrictEqual(aoa.slice(3).map(r => r[2]), ['08:00:00', '08:00:05', '09:00:01', '09:01:00']);
});

test('엑셀 기능을 불러오지 못하면 CSV로 대체하지 않고 기록을 보존한다', async () => {
  const x = makeApp();
  x.stored = oldAndNewRows();
  await x.api.download();
  const c = makeApp({ noXlsx: true });
  c.stored = oldAndNewRows();
  await assert.rejects(c.api.download(), /엑셀 기능을 불러오지 못했습니다/);
  assert.strictEqual(c.downloads.length, 0);
  assert.strictEqual(c.stored.length, oldAndNewRows().length);
  assert.strictEqual(c.xlsxTried, true, '엑셀 라이브러리가 아직 없으면 내보낼 때 한 번 받아 본다');
  assert.notStrictEqual(x.xlsxTried, true, '이미 받아 둔 경우 다시 받지 않는다');
});
