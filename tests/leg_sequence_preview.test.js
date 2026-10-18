/*
 * A → B → C 연속 주행 지도 — 지도 위에 실제로 남아 있는 선을 센다
 * 실행: node --test tests/*.test.js
 *
 *   A 주행 중           : A(지나온 회색 + 남은 파랑)       B 없음
 *   A 남은 거리 200m    : A 그대로 + B 전체(보라)
 *   A 완료 → B 활성     : A 선 모두 내려감, B 미리보기 내려감, B 활성(회색+파랑) 하나뿐
 *   B 남은 거리 200m    : B + C(보라)
 *   C(마지막)           : 미리보기 없음
 * index.html 의 실제 applyFixedRoute · drawRouteLines · clearRoute · maybePreviewNextRoute 를 가짜 지도 위에서 돌린다.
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

const FUNCS = ['haversine', 'cloneLatLngList', 'cloneRouteSteps', 'normalizeFixedRoute', 'cumulativeMeters',
  'alignRouteSteps', 'routeCandidates', 'projectOnSegment', 'resolveTurn', 'descAction', 'isActionable',
  'buildCumulative', 'applyFixedRoute', 'clearRoute', 'clearMapLayers', 'drawRouteLines', 'repaintProgress',
  'placeEndpointMarkers', 'placeCameraForNewRoute', 'routeFor', 'lockedRouteFor', 'firstActionableStep', 'turnPhrase', 'spokenMeters',
  'showNextTurnBanner', 'hideNextTurnBanner', 'announceNextLeg',
  'clearNextRoutePreview', 'drawNextRoutePreview', 'maybePreviewNextRoute'];
const CONSTS = ['NEXT_ROUTE_PREVIEW_M', 'NEXT_ROUTE_COLOR', 'TURN_TYPE', 'NOT_A_TURN', 'DESC_HINTS',
  'STEP_ALIGN_WINDOW_M', 'STEP_ALIGN_MAX_LATERAL_M'];

/* 1km 짜리 세 구간: A 북쪽, B 동쪽, C 남쪽 — 끝과 시작이 이어진다 */
const O = [37.50, 127.00];
const N = [37.50 + 1000 / 111195, 127.00];
const NE = [N[0], 127.00 + 1000 / 88200];
const E = [O[0], NE[1]];
const FIXED = {
  A: { coords: [O, N], steps: [], totalM: 1000, totalSec: 120 },
  B: { coords: [N, NE], steps: [], totalM: 1000, totalSec: 120 },
  C: { coords: [NE, E], steps: [], totalM: 1000, totalSec: 120 },
};
const LEGS = [
  { id: 'A', sLL: O, eLL: N, e: 'N' },
  { id: 'B', sLL: N, eLL: NE, e: 'NE' },
  { id: 'C', sLL: NE, eLL: E, e: 'E' },
];

function makeApp(){
  const onMap = new Set();
  const camera = [];
  const src = `
    const APP_MODE = false;
    ${CONSTS.map(extractConst).join('\n')}
    let legs = __legs, legIdx = 0, editMode = false;
    let nextLine = null, nextPreviewFor = null, nextPreviewStep = null, keepCameraForLegId = null;
    let remainLine = null, passedLine = null, startMarker = null, endMarker = null;
    let routeCoords = [], routeCum = [], routeSteps = [], routeTotalM = 0, routeTotalSec = 0, routeGeoM = 0;
    let activeRouteLegId = null, routeIsFallback = false, routeEndJoined = false;
    let curStepIdx = 0, progressM = 0, progressIdx = 0, progressInit = false, lastMatchAt = 0;
    let offRouteCount = 0, offRouteSpoken = false, announced = {};
    let followMode = true, lastPos = [37.5, 127.0];
    const FIXED_ROUTES = __fixed;
    let ACTIVE_PKG = null;
    const map = { setCenter(){ __camera.push('setCenter'); } };
    function fitRoute(){ __camera.push('fitRoute'); }
    function currentSector(){ return null; }
    function speak(){} function toast(){}
    function showTurn(){} function renderStepsList(){} function updateStats(){} function refreshGuidance(){}
    function applyRouteProgressCheckpoint(){}
    function legTransitionStart(){ return {}; }
    async function fetchLegCoords(){ throw new Error('고정경로만 쓴다'); }
    function pinIcon(){ return ''; }
    const els = {};
    function $(id){ return els[id] || (els[id] = { textContent: '', classList: { add(){}, remove(){}, contains(){ return false; }, toggle(){} } }); }
    function LL(lat, lng){ return [lat, lng]; }
    function Shape(o){ this.o = o; if (o.map) __onMap.add(this);
      this.setMap = m => { if (m === null) __onMap.delete(this); else __onMap.add(this); };
      this.setPath = p => { this.o.path = p; }; }
    const Tmapv3 = { Polyline: Shape, Marker: Shape, Size: function(){} };
    ${FUNCS.map(extractFunction).join('\n')}
    this.api = {
      maybePreviewNextRoute,
      /** 구간 완료 → 다음 구간 활성 (applyLeg → fetchTmapRoute → applyFixedRoute 와 같은 순서) */
      advance(continuous){
        legIdx++;
        keepCameraForLegId = continuous ? legs[legIdx].id : null;
        nextPreviewFor = null;
        const leg = legs[legIdx];
        applyFixedRoute(FIXED_ROUTES[leg.id], leg.sLL, leg.eLL, leg.id);
      },
      start(){ const leg = legs[legIdx]; applyFixedRoute(FIXED_ROUTES[leg.id], leg.sLL, leg.eLL, leg.id); },
      get legIdx(){ return legIdx; },
      get activeRouteLegId(){ return activeRouteLegId; },
      NEXT_ROUTE_COLOR,
    };
  `;
  const ctx = { __legs: LEGS, __fixed: FIXED, __onMap: onMap, __camera: camera,
    Math, Number, Array, isFinite, String, Object, Promise, Set, console: { warn(){} } };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  const lines = () => Array.from(onMap).filter(s => s.o.strokeColor);
  /** 지도 위 선을 [색, 첫 점] 으로 — 어느 구간 선인지 첫 점 위도로 가린다 */
  const describe = () => lines().map(s => {
    const color = s.o.strokeColor === ctx.api.NEXT_ROUTE_COLOR ? 'next' : s.o.strokeColor === '#3b82f6' ? 'remain' : 'passed';
    const p = s.o.path[0];
    const same = q => Math.abs(p[0] - q[0]) < 1e-9 && Math.abs(p[1] - q[1]) < 1e-9;
    const leg = same(O) ? 'A' : same(N) ? 'B' : same(NE) ? 'C' : '?';
    return color + ':' + leg;
  }).sort();
  return Object.assign(ctx.api, { lines, describe, camera });
}

test('A → B → C — 200m 전에 다음 구간이 더해지고, 완료하면 이전 경로가 사라진다', async () => {
  const app = makeApp();
  app.start();
  assert.deepStrictEqual(app.describe(), ['passed:A', 'remain:A'], 'A 주행 중에는 B 가 없다');

  await app.maybePreviewNextRoute(201);
  assert.deepStrictEqual(app.describe(), ['passed:A', 'remain:A'], '201m 에서는 B 를 그리지 않는다');

  await app.maybePreviewNextRoute(200);
  assert.deepStrictEqual(app.describe(), ['next:B', 'passed:A', 'remain:A'], '200m — A 를 지우지 않고 B 를 더한다');
  assert.strictEqual(app.activeRouteLegId, 'A', '미리보기는 활성 경로를 바꾸지 않는다');

  app.advance(true);   // A 완료
  assert.deepStrictEqual(app.describe(), ['passed:B', 'remain:B'], 'A 선과 B 미리보기가 남으면 안 된다 (중복·잔존)');
  assert.strictEqual(app.activeRouteLegId, 'B');

  await app.maybePreviewNextRoute(150);
  assert.deepStrictEqual(app.describe(), ['next:C', 'passed:B', 'remain:B']);

  app.advance(true);   // B 완료 → C (마지막)
  assert.deepStrictEqual(app.describe(), ['passed:C', 'remain:C']);
  await app.maybePreviewNextRoute(10);
  assert.deepStrictEqual(app.describe(), ['passed:C', 'remain:C'], '마지막 구간에는 다음 구간이 없다');
});

test('이어 달리는 전환에서는 지도 중심·배율을 옮기지 않는다 (구간을 손으로 고를 때만 맞춘다)', async () => {
  const app = makeApp();
  app.start();
  assert.deepStrictEqual(Array.from(app.camera), ['setCenter'], '처음 고를 때는 예전처럼 맞춘다');
  await app.maybePreviewNextRoute(100);
  app.advance(true);
  assert.deepStrictEqual(Array.from(app.camera), ['setCenter'], '주행 중 전환은 카메라를 건드리지 않는다');
  app.advance(false);   // 정차 중 "다음 구간" 버튼 — 예전처럼 맞춘다
  assert.deepStrictEqual(Array.from(app.camera), ['setCenter', 'setCenter']);
});
