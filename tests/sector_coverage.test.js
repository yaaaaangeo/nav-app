/*
 * 자율주행 구역 — 도로별 오전·오후 주행 현황
 * 실행: node --test tests/*.test.js
 *
 * 오전만 핑크 · 오후만 초록 · 같은 도로 조각을 오전·오후 모두 → 갈색 · 안 달림 → 기존 파랑
 * 지금 시각으로 전체를 칠하는 것이 아니라 도로 조각마다 실제 주행 시간대를 기록한다.
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.join(__dirname, '..');
const HTML = fs.readFileSync(path.join(ROOT, 'index.html'), 'utf8');
const ROUTES = JSON.parse(fs.readFileSync(path.join(ROOT, 'routes.json'), 'utf8'));

function extractFunction(name){
  const start = HTML.search(new RegExp('function ' + name + '\\s*\\('));
  assert.ok(start >= 0, name + ' 함수를 찾지 못했습니다');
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

const FUNCS = ['haversine', 'bearing', 'bearingDiff', 'kstParts', 'roadCoords', 'lsGet', 'lsSet',
  'drivePeriodKST', 'coverageColor', 'buildCoverageIndex', 'coverageProject', 'matchCoverageCell', 'stepCoverage',
  'coverageLines', 'coverageKm', 'loadCoverageStore', 'pruneCoverageStore', 'saveSectorCoverage', 'restoreSectorCoverage'];
const CONSTS = ['COVERAGE_COLORS', 'COVERAGE_CELL_M', 'COVERAGE_MATCH_MAX_M', 'COVERAGE_HEADING_TOL_DEG',
  'COVERAGE_AMBIGUITY_M', 'COVERAGE_MAX_ACC_M', 'COVERAGE_CONFIRM', 'COVERAGE_FILL_MAX_M', 'COVERAGE_TWIN_M', 'COVERAGE_GRID_DEG'];

/** splitHour: DRIVE_PERIOD_SPLIT_HOUR_KST 를 바꿔 본다 (한 값으로 기준이 바뀌는지) */
function makeApp({ roads = [], storage = new Map(), splitHour } = {}){
  const split = splitHour != null ? splitHour : Number(HTML.match(/const DRIVE_PERIOD_SPLIT_HOUR_KST\s*=\s*(\d+)/)[1]);
  const src = `
    const DRIVE_PERIOD_SPLIT_HOUR_KST = ${split};
    const COVERAGE_AM = 1, COVERAGE_PM = 2;
    ${CONSTS.map(extractConst).join('\n')}
    const K = { sectorCoverage: 'nav3-sector-coverage' };
    const localStorage = { getItem: k => __st.has(k) ? __st.get(k) : null, setItem: (k, v) => __st.set(k, String(v)) };
    const sc = { sector: [[0,0],[0,1],[1,1]], roads: __roads };
    function currentSector(){ return sc; }
    function sectorTrailKey(){ return '강남-e'; }
    let coverageMarks = {}, coverageStep = { last: null, run: 0, runStart: 0 }, lastCoverageSaveAt = 0;
    ${FUNCS.map(extractFunction).join('\n')}
    const index = buildCoverageIndex(__roads);
    this.api = {
      index, drivePeriodKST, coverageColor, matchCoverageCell, coverageLines, coverageKm, buildCoverageIndex,
      COVERAGE_COLORS, DRIVE_PERIOD_SPLIT_HOUR_KST,
      get marks(){ return coverageMarks; },
      fix(lat, lng, heading, date, acc){
        return stepCoverage(coverageStep, index, coverageMarks,
          { lat, lng, heading, acc: acc == null ? 5 : acc, period: drivePeriodKST(date) });
      },
      breakRun(){ coverageStep = { last: null, run: 0, runStart: 0 }; },
      save(d){ saveSectorCoverage(d); },
      restore(d){ restoreSectorCoverage(d); },
    };
  `;
  const ctx = { __roads: roads, __st: storage, Math, Number, Array, isFinite, String, Object, Set, Map, JSON, Date };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return Object.assign(ctx.api, { storage });
}

/* ── 시험용 도로 (위도 1° ≈ 111.2km, 경도 1° ≈ 88.2km @37.5°) ── */
const LAT0 = 37.5, LNG0 = 127.0;
const dLat = m => m / 111195, dLng = m => m / 88200;
const P = (eastM, northM) => [LAT0 + dLat(northM), LNG0 + dLng(eastM)];
// A: 동쪽으로 300m (한 방향 링크) · A': 같은 길 서쪽 방향 링크 (북쪽 6m) · C: 30m 북쪽의 나란한 동쪽 방향 도로
// B: A 가운데(150m)를 남→북으로 가로지르는 골목 (짝 없음)
const A  = { id: 'A',  c: [P(0, 0), P(150, 0), P(300, 0)], ln: 2 };
const A2 = { id: 'A2', c: [P(300, 6), P(150, 6), P(0, 6)], ln: 2 };
const B  = { id: 'B',  c: [P(150, -150), P(150, 150)], ln: 1 };
const Cp = { id: 'C',  c: [P(0, 30), P(300, 30)], ln: 2 };
const ROADS = [A, A2, B, Cp];

const KST = (h, m) => new Date(Date.UTC(2026, 9, 15, h - 9, m || 0));   // 2026-10-15 h:m KST
const AM = KST(9), PM = KST(15);

/** 도로를 따라 달린다 (east/north m 함수, 8m 간격) */
function driveEast(app, northM, fromE, toE, date, opt){
  opt = opt || {};
  const step = 8 * Math.sign(toE - fromE), heading = toE > fromE ? 90 : 270;
  for (let e = fromE; step > 0 ? e <= toE : e >= toE; e += step){
    const j = opt.jitter ? (Math.sin(e * 7.3) * opt.jitter) : 0;
    const p = P(e, northM + j);
    app.fix(p[0], p[1], heading, date, opt.acc);
  }
}
function driveNorth(app, eastM, fromN, toN, date){
  for (let n = fromN; n <= toN; n += 8){ const p = P(eastM, n); app.fix(p[0], p[1], 0, date); }
}
const roadOf = id => id.split('@')[0];
const marked = app => Object.keys(app.marks).map(id => roadOf(id) + ':' + app.marks[id]);

test('오전 = 00:00~11:59, 오후 = 12:00~23:59 (KST) — 기준은 상수 하나로 바뀐다', () => {
  const app = makeApp();
  assert.strictEqual(app.DRIVE_PERIOD_SPLIT_HOUR_KST, 12);
  assert.strictEqual(app.drivePeriodKST(KST(0, 0)), 'am');
  assert.strictEqual(app.drivePeriodKST(KST(11, 59)), 'am');
  assert.strictEqual(app.drivePeriodKST(KST(12, 0)), 'pm');
  assert.strictEqual(app.drivePeriodKST(KST(23, 59)), 'pm');
  const app13 = makeApp({ splitHour: 13 });
  assert.strictEqual(app13.drivePeriodKST(KST(12, 30)), 'am');
  assert.strictEqual(app13.drivePeriodKST(KST(13, 0)), 'pm');
});

test('색 — 오전만 핑크, 오후만 초록, 둘 다 갈색, 안 달림은 기존 색(null)', () => {
  const app = makeApp();
  assert.strictEqual(app.coverageColor(1), app.COVERAGE_COLORS.am);
  assert.strictEqual(app.coverageColor(2), app.COVERAGE_COLORS.pm);
  assert.strictEqual(app.coverageColor(3), app.COVERAGE_COLORS.both);
  assert.strictEqual(app.coverageColor(0), null);
  assert.strictEqual(app.COVERAGE_COLORS.am, '#ec4899');
  assert.strictEqual(app.COVERAGE_COLORS.pm, '#16a34a');
  assert.strictEqual(app.COVERAGE_COLORS.both, '#92400e');
});

test('도로를 25m 조각으로 나눈다 — 양방향 짝 링크는 한 방향만, 짝 없는 길은 양쪽 다', () => {
  const app = makeApp({ roads: ROADS });
  const cellsOf = id => app.index.cells.filter(c => roadOf(c.rid) === id);
  assert.strictEqual(cellsOf('A').length, 12);                       // 300m / 25m
  assert.ok(cellsOf('A').every(c => c.len <= 25 + 1e-6));
  assert.ok(cellsOf('A').every(c => c.directed), 'A 는 A2 와 짝 — 한 방향');
  assert.ok(cellsOf('B').every(c => !c.directed), 'B 는 짝이 없다');
  assert.ok(cellsOf('C').every(c => !c.directed));
});

test('오전에 달린 도로는 핑크 — 그 도로만, 반대 방향 짝 링크·나란한 길은 칠하지 않는다', () => {
  const app = makeApp({ roads: ROADS });
  driveEast(app, 0, 0, 300, AM, { jitter: 4 });
  const roads = new Set(marked(app).map(x => x.split(':')[0]));
  assert.deepStrictEqual(Array.from(roads), ['A']);
  assert.ok(Object.values(app.marks).every(f => f === 1), '오전 비트만');
  assert.ok(Object.keys(app.marks).length >= 11, 'A 거의 전 구간 ' + Object.keys(app.marks).length);
  const lines = app.coverageLines(app.index, app.marks);
  assert.strictEqual(lines.am.length, 1, '이어지는 조각은 한 선으로');
  assert.strictEqual(lines.pm.length + lines.both.length, 0);
});

test('오후에 달린 도로는 초록', () => {
  const app = makeApp({ roads: ROADS });
  driveEast(app, 30, 0, 300, PM);
  assert.ok(marked(app).every(x => x.startsWith('C:2')));
});

test('같은 도로를 오전·오후 모두 달리면 겹친 부분만 갈색 — 나머지는 핑크로 남는다', () => {
  const app = makeApp({ roads: ROADS });
  driveEast(app, 0, 0, 300, AM);
  driveEast(app, 0, 0, 140, PM);                                    // 오후에는 앞 절반만
  const km = app.coverageKm(app.index, app.marks);
  assert.ok(km.both > 0.12 && km.both < 0.17, '갈색 ' + km.both);
  assert.ok(km.am > 0.12 && km.am < 0.18, '핑크 ' + km.am);
  assert.strictEqual(km.pm, 0);
  const lines = app.coverageLines(app.index, app.marks);
  assert.strictEqual(lines.both.length, 1);
  assert.strictEqual(lines.am.length, 1);
});

test('GPS 선이 교차한 것만으로는 갈색이 되지 않는다 — 오전 A, 오후 A 를 가로지르는 B', () => {
  const app = makeApp({ roads: ROADS });
  driveEast(app, 0, 0, 300, AM);
  driveNorth(app, 150, -150, 150, PM);
  const aFlags = Object.keys(app.marks).filter(id => roadOf(id) === 'A').map(id => app.marks[id]);
  assert.ok(aFlags.every(f => f === 1), 'A 는 오전(핑크)만: ' + aFlags.join(','));
  const bFlags = Object.keys(app.marks).filter(id => roadOf(id) === 'B').map(id => app.marks[id]);
  assert.ok(bFlags.length >= 10 && bFlags.every(f => f === 2), 'B 는 오후(초록)');
  assert.strictEqual(app.coverageKm(app.index, app.marks).both, 0);
});

test('반대 방향으로 달리면 그 방향 링크(A2)에 기록된다 — A(동쪽 방향)와 섞이지 않는다', () => {
  const app = makeApp({ roads: ROADS });
  driveEast(app, 0, 0, 300, AM);
  driveEast(app, 6, 300, 0, PM);                                    // 서쪽으로 (A2)
  assert.ok(Object.keys(app.marks).filter(id => roadOf(id) === 'A').every(id => app.marks[id] === 1));
  assert.ok(Object.keys(app.marks).filter(id => roadOf(id) === 'A2').every(id => app.marks[id] === 2));
  assert.strictEqual(app.coverageKm(app.index, app.marks).both, 0, '방향이 다른 링크는 같은 도로 조각이 아니다');
});

test('오차가 큰 측위·방향 모르는 측위·한 번만 대응된 측위는 기록하지 않는다', () => {
  const app = makeApp({ roads: ROADS });
  driveEast(app, 0, 0, 300, AM, { acc: 50 });
  assert.strictEqual(Object.keys(app.marks).length, 0, '오차 50m');
  const p = P(100, 0), q = P(108, 0);
  app.fix(p[0], p[1], null, AM); app.fix(q[0], q[1], null, AM);
  assert.strictEqual(Object.keys(app.marks).length, 0, '방향 없음');
  app.fix(p[0], p[1], 90, AM);
  assert.strictEqual(Object.keys(app.marks).length, 0, '한 번 대응으로는 기록하지 않는다 (연속 2회)');
  app.fix(q[0], q[1], 90, AM);
  assert.ok(Object.keys(app.marks).length >= 1);
});

test('도로에서 15m 넘게 떨어진 측위는 그 도로로 보지 않는다', () => {
  const app = makeApp({ roads: [A] });
  driveEast(app, 20, 0, 300, AM);
  assert.strictEqual(Object.keys(app.marks).length, 0);
});

test('나란한 같은 방향 도로가 3m 간격이면 어느 쪽인지 모른다 — 기록하지 않는다', () => {
  const D = { id: 'D', c: [P(0, 3), P(300, 3)], ln: 2 };
  const app = makeApp({ roads: [A, D] });
  driveEast(app, 1.5, 0, 300, AM);
  assert.strictEqual(Object.keys(app.marks).length, 0);
});

test('앱을 다시 켜도 오늘 기록이 되살아나고, 같은 구역을 다시 달리면 이어서 쌓인다', () => {
  const storage = new Map();
  const app1 = makeApp({ roads: ROADS, storage });
  driveEast(app1, 0, 0, 300, AM);
  app1.save(KST(10));
  const app2 = makeApp({ roads: ROADS, storage });                  // 재실행
  app2.restore(KST(15));
  assert.deepStrictEqual({ ...app2.marks }, { ...app1.marks }, '오전 기록이 오후에도 남아 있다');
  driveEast(app2, 0, 0, 300, PM);
  assert.ok(Object.keys(app2.marks).filter(id => roadOf(id) === 'A').every(id => app2.marks[id] === 3), '갈색');
  app2.save(KST(16));
  const app3 = makeApp({ roads: ROADS, storage });
  app3.restore(KST(17));
  assert.ok(app3.coverageKm(app3.index, app3.marks).both > 0.28);
});

test('저장은 합친다 — 메모리에 없는 조각이라도 저장된 기록을 지우지 않는다', () => {
  const storage = new Map();
  const app1 = makeApp({ roads: ROADS, storage });
  driveEast(app1, 0, 0, 300, AM);
  app1.save(KST(10));
  const app2 = makeApp({ roads: ROADS, storage });                  // 되살리지 않고 다른 길만 달림
  driveEast(app2, 30, 0, 300, AM);
  app2.save(KST(11));
  const app3 = makeApp({ roads: ROADS, storage });
  app3.restore(KST(11, 30));
  const roads = new Set(Object.keys(app3.marks).map(roadOf));
  assert.ok(roads.has('A') && roads.has('C'));
});

test('날짜가 바뀌면(KST 자정) 지난 기록은 지운다 — 구역 궤적과 같은 날짜별 정책', () => {
  const storage = new Map();
  const app1 = makeApp({ roads: ROADS, storage });
  driveEast(app1, 0, 0, 300, PM);
  app1.save(KST(23, 50));
  const app2 = makeApp({ roads: ROADS, storage });
  app2.restore(new Date(KST(23, 50).getTime() + 20 * 60 * 1000));   // 다음 날 00:10 KST
  assert.strictEqual(Object.keys(app2.marks).length, 0);
});

/* ── 실제 구역 데이터 ── */

test('역삼동(강남-e) 실제 HD맵 도로 — 한 링크를 따라 달리면 그 링크만 칠하고 반대 방향 짝은 칠하지 않는다', () => {
  const roads = ROUTES.scMeta['강남-e'].roads;
  const app = makeApp({ roads });
  const R = 6371000, rad = x => x * Math.PI / 180;
  const hv = (a, b) => 2 * R * Math.asin(Math.sqrt(Math.sin(rad(b[0] - a[0]) / 2) ** 2 +
    Math.cos(rad(a[0])) * Math.cos(rad(b[0])) * Math.sin(rad(b[1] - a[1]) / 2) ** 2));
  const len = r => r.c.reduce((s, p, i) => i ? s + hv(r.c[i - 1], p) : 0, 0);
  // 짝 링크가 있고 150m 넘는 곧은 2차로 이상 도로를 하나 고른다
  const twinOf = r => roads.find(o => o !== r && hv(r.c[0], o.c[o.c.length - 1]) < 15 && hv(r.c[r.c.length - 1], o.c[0]) < 15);
  const road = roads.find(r => r.ln >= 2 && len(r) > 150 && r.c.length <= 4 && twinOf(r));
  assert.ok(road, '시험할 도로가 없다');
  const twin = twinOf(road);
  // 도로를 따라 8m 간격으로, 오른쪽으로 2~4m 흔들리며 달린다
  let marks = 0;
  for (let i = 1; i < road.c.length; i++){
    const a = road.c[i - 1], b = road.c[i], d = hv(a, b);
    const y = Math.sin(rad(b[1] - a[1])) * Math.cos(rad(b[0]));
    const x = Math.cos(rad(a[0])) * Math.sin(rad(b[0])) - Math.sin(rad(a[0])) * Math.cos(rad(b[0])) * Math.cos(rad(b[1] - a[1]));
    const brg = (Math.atan2(y, x) * 180 / Math.PI + 360) % 360;
    for (let m = 0; m < d; m += 8){
      const t = m / d, off = 2 + (m % 3);
      const nx = Math.cos(rad(brg + 90)) * off, ny = Math.sin(rad(brg + 90)) * off;
      app.fix(a[0] + (b[0] - a[0]) * t + nx / 111195, a[1] + (b[1] - a[1]) * t + ny / 88200, brg, AM);
    }
  }
  const ids = Object.keys(app.marks);
  const mine = ids.filter(id => roadOf(id) === road.id);
  assert.ok(mine.length >= Math.floor(len(road) / 25) - 1, `칠한 조각 ${mine.length} / 도로 ${len(road).toFixed(0)}m`);
  assert.ok(!ids.some(id => roadOf(id) === twin.id), '반대 방향 짝 링크를 칠했다');
  const others = ids.filter(id => roadOf(id) !== road.id);
  assert.ok(others.length <= 2, '이어지는 다른 링크 끝을 조금 넘는 정도만 허용: ' + others.join(', '));
});

/* ── 앱 배선 ── */

test('배선 — 주행 측위마다 도로 판정, 궤적 저장·복원에 함께, 범례에 오전·오후·둘 다·미주행', () => {
  const drive = extractFunction('updateSectorDriving');
  assert.match(drive, /updateSectorCoverage\(lat, lng, heading, lastAccuracy, now\)/);
  assert.match(drive, /appendTrailPoint\(lat, lng, drivePeriodKST\(now\)\)/);
  assert.match(extractFunction('saveSectorTrail'), /saveSectorCoverage\(/);
  const restore = extractFunction('restoreSectorTrail');
  assert.ok(restore.indexOf('restoreSectorCoverage') < restore.indexOf('inTrailRetentionWindow'),
    '오전 기록은 보존 시간대 밖에서도 되살린다');
  assert.match(extractFunction('clearSectorTrail'), /clearSectorCoverage\(\)/);
  const legend = extractFunction('renderTrailStats');
  ['오전 ', '오후 ', '오전+오후 ', '미주행 '].forEach(t => assert.ok(legend.includes(t), t));
  assert.match(extractFunction('renderSectorRoads'), /renderSectorCoverage\(\)/);
  assert.match(HTML, /sectorCoverage\s*:\s*'nav3-sector-coverage'/);
});
