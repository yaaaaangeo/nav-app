/*
 * 성능 개선(2026-10-19) 회귀 — 빠르게 바꾼 경로가 예전과 같은 결과를 내는지
 *  · repaintProgress: LatLng 를 측위마다 새로 만들지 않고 그릴 때 만든 것을 나눠 쓴다 — 회색/파랑 선 좌표는 예전과 같다
 *  · renderSectorCoverage: 색 구성이 같으면 레이어를 지우고 새로 만들지 않고 선만 바꾼다 — 새 색이 생기면 예전처럼 새로
 *  · loadXlsx: 엑셀 라이브러리는 한 번만 받고, 실패하면 다음에 다시 받는다
 * 실행: node --test tests/*.test.js
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const HTML = fs.readFileSync(path.join(__dirname, '..', 'index.html'), 'utf8');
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

/* ── repaintProgress ── */

/** 예전 구현 (2026-10-18 까지) — 비교 기준 */
function oldRepaint(routeCoords, routeCum, progressIdx, progressM){
  const seg = Math.max(0, Math.min(progressIdx, routeCoords.length - 2));
  const a = routeCoords[seg], b = routeCoords[seg + 1];
  const len = (routeCum[seg + 1] - routeCum[seg]) || 0;
  const t = len > 0 ? Math.max(0, Math.min(1, (progressM - routeCum[seg]) / len)) : 0;
  const cut = [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t];
  return { passed: routeCoords.slice(0, seg + 1).concat([cut]), remain: [cut].concat(routeCoords.slice(seg + 1)) };
}

function makeRouteApp(){
  const src = `
    let routeCoords = [], routeCum = [], routeLL = null, progressIdx = 0, progressM = 0;
    let passedLine = null, remainLine = null;
    const map = {};
    let llMade = 0;
    function LL(lat, lng){ llMade++; return { lat, lng }; }
    function clearNextRoutePreview(){}
    function Shape(o){ this.path = o.path; this.setPath = p => { this.path = p; }; }
    const Tmapv3 = { Polyline: Shape };
    ${extractFunction('drawRouteLines')}
    ${extractFunction('repaintProgress')}
    this.api = {
      setRoute(coords){ routeCoords = coords; routeCum = [0];
        for (let i = 1; i < coords.length; i++) routeCum.push(routeCum[i - 1] + Math.hypot(coords[i][0] - coords[i - 1][0], coords[i][1] - coords[i - 1][1]) * 1e5); },
      draw(){ drawRouteLines(); },
      repaint(idx, m){ progressIdx = idx; progressM = m; repaintProgress(); },
      get cum(){ return routeCum; }, get coords(){ return routeCoords; },
      paths(){ const f = p => p.map(q => [q.lat, q.lng]); return { passed: f(passedLine.path), remain: f(remainLine.path) }; },
      get llMade(){ return llMade; },
    };`;
  const ctx = { Math, Object, Array };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return ctx.api;
}

test('repaintProgress: 회색·파랑 선 좌표가 예전 구현과 같다 (여러 경로·진행 위치)', () => {
  let seed = 3; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  for (let r = 0; r < 20; r++){
    const app = makeRouteApp();
    const n = 2 + Math.floor(rnd() * 60);
    const coords = []; let la = 37.5, ln = 127;
    for (let i = 0; i < n; i++){ coords.push([la, ln]); la += (rnd() - 0.3) * 0.001; ln += (rnd() - 0.3) * 0.001; }
    if (rnd() < 0.2 && n > 3) coords[2] = coords[1].slice();   // 길이 0 선분
    app.setRoute(coords);
    app.draw();
    const total = app.cum[app.cum.length - 1];
    for (let k = 0; k < 30; k++){
      const idx = Math.floor(rnd() * (n + 2)) - 1;          // 범위 밖 인덱스도
      const m = (rnd() * 1.2 - 0.1) * total;
      app.repaint(idx, m);
      assert.deepStrictEqual(JSON.parse(JSON.stringify(app.paths())), oldRepaint(coords, app.cum, idx, m));
    }
  }
});

test('repaintProgress: 측위마다 LatLng 를 1개(나누는 점)만 새로 만든다 · 경로가 바뀌면 다시 만든다', () => {
  const app = makeRouteApp();
  const coords = Array.from({ length: 500 }, (_, i) => [37.5 + i * 0.0001, 127]);
  app.setRoute(coords);
  app.draw();
  const before = app.llMade;
  for (let k = 0; k < 100; k++) app.repaint(k * 4, app.cum[k * 4] + 3);
  assert.strictEqual(app.llMade - before, 100);
  // 다른 경로 배열로 바뀌면(그리기 전에 다시 칠해도) 새 좌표로 칠한다
  const other = Array.from({ length: 50 }, (_, i) => [37.6, 127 + i * 0.0001]);
  app.setRoute(other);
  app.repaint(10, app.cum[10]);
  assert.deepStrictEqual(JSON.parse(JSON.stringify(app.paths())), oldRepaint(other, app.cum, 10, app.cum[10]));
});

/* ── renderSectorCoverage ── */

function makeCoverageApp(){
  const log = { polylines: 0, addLayer: [], removeLayer: [], raise: 0, nulls: 0, warn: 0 };
  const src = `
    const COVERAGE_COLORS = { am: '#f0a', pm: '#0f0', both: '#a52' };
    const SECTOR_ROAD_FALLBACK_MAX = 300;
    let coverageLayerLines = [], coverageLayerSlots = null, coverageDirty = false, lastCoverageDrawAt = 0;
    let coverageMarks = { x: 1 };
    let __lines = { am: [], pm: [], both: [] };
    let nextId = 100;
    const layers = new Set();
    const map = { vsmMap(){ return {
      removeLayer(id){ __log.removeLayer.push(id); layers.delete(id); },
      addLayer(spec){ if (__fail.add) throw new Error('addLayer 실패'); __log.addLayer.push(spec.id + ':' + spec.map.data.features.length); layers.add(spec.id); },
      hasLayer(id){ return layers.has(id); },
    }; } };
    function LL(a, b){ return [a, b]; }
    function Shape(o){ __log.polylines++; const id = nextId++; layers.add(id);
      this.color = o.strokeColor; this._shape_data = { layerId: id, stackId: 's' + id };
      this.setMap = m => { if (m === null){ __log.nulls++; layers.delete(id); } }; }
    const Tmapv3 = { Polyline: Shape };
    function currentCoverageIndex(){ return {}; }
    function coverageLines(){ return __lines; }
    function raiseSectorTrail(){ __log.raise++; }
    function renderTrailStats(){}
    function setSectorHint(){}
    const console = { warn(){ __log.warn++; } };
    ${['addLinesLayer', 'linesLayerSpec', 'replaceLinesLayer', 'clearSectorCoverageLayers', 'renderSectorCoverage'].map(extractFunction).join('\n')}
    const linesLayerShapes = new WeakSet();
    this.api = {
      set(l){ __lines = Object.assign({ am: [], pm: [], both: [] }, l); },
      render(){ renderSectorCoverage(); },
      clear(){ clearSectorCoverageLayers(); },
      dropAll(){ layers.clear(); },
      colors(){ return JSON.stringify(coverageLayerLines.map(p => p.color)); },
      get count(){ return coverageLayerLines.length; },
    };`;
  const fail = { add: false };
  const ctx = { __log: log, __fail: fail, Math, Object, Array, WeakSet, Set, Date, Error };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return { api: ctx.api, log, fail };
}

const L = (n, off = 0) => Array.from({ length: n }, (_, i) => [[37.5 + off + i * 0.001, 127], [37.5 + off + i * 0.001, 127.001]]);

test('renderSectorCoverage: 색 구성이 같으면 레이어를 새로 만들지 않고 선만 바꾼다 (궤적도 다시 올리지 않는다)', () => {
  const { api, log } = makeCoverageApp();
  api.set({ am: L(2) });
  api.render();
  assert.strictEqual(log.polylines, 1);
  assert.strictEqual(log.raise, 1, '처음 그릴 때는 예전처럼 궤적을 올린다');
  assert.strictEqual(api.colors(), JSON.stringify(['#f0a']));
  const id = log.addLayer[0].split(':')[0];
  api.set({ am: L(5) });
  api.render();
  api.set({ am: L(9) });
  api.render();
  assert.strictEqual(log.polylines, 1, '새 선을 만들지 않는다');
  assert.strictEqual(log.nulls, 0, '선을 지우지 않는다');
  assert.strictEqual(log.raise, 1);
  assert.strictEqual(JSON.stringify(log.addLayer.slice(1)), JSON.stringify([id + ':5', id + ':9']), '같은 레이어 id 에 새 선');
  assert.strictEqual(api.colors(), JSON.stringify(['#f0a']));
});

test('renderSectorCoverage: 새 색이 생기거나 없어지면 예전처럼 전부 새로 (오전·오후·갈색 순서)', () => {
  const { api, log } = makeCoverageApp();
  api.set({ both: L(1) });
  api.render();
  api.set({ am: L(2), both: L(1) });   // 오전이 새로 생김 — 갈색이 위에 있어야 하므로 전부 새로
  api.render();
  assert.strictEqual(api.colors(), JSON.stringify(['#f0a', '#a52']));
  assert.strictEqual(log.polylines, 3);
  assert.strictEqual(log.raise, 2);
  api.set({ am: L(3), pm: L(1), both: L(1) });
  api.render();
  assert.strictEqual(api.colors(), JSON.stringify(['#f0a', '#0f0', '#a52']));
  api.set({ am: L(3), pm: L(1), both: [] });   // 갈색이 없어짐
  api.render();
  assert.strictEqual(api.colors(), JSON.stringify(['#f0a', '#0f0']));
  api.set({});                                    // 전부 없어짐
  api.render();
  assert.strictEqual(api.count, 0);
});

test('renderSectorCoverage: 레이어가 사라졌거나 바꾸기에 실패하면 새로 그린다 · 지운 뒤에는 새로', () => {
  const { api, log, fail } = makeCoverageApp();
  api.set({ am: L(2) });
  api.render();
  api.dropAll();                // 지도 쪽에서 레이어가 없어짐
  api.render();
  assert.strictEqual(log.polylines, 2);
  api.clear();                  // 도로를 다시 그릴 때(renderSectorRoads) 처럼
  api.render();
  assert.strictEqual(log.polylines, 3);
  fail.add = true;              // 내부 API 실패 → 개별 선으로 대신 그림 → 다음에도 매번 새로
  api.render();
  assert.ok(log.warn >= 1);
  const n = log.polylines;
  api.render();
  assert.ok(log.polylines > n, '개별 선으로 그린 경우에는 선만 바꾸지 않는다');
});

test('renderSectorRoads: 도로 레이어를 새로 만든 뒤에는 주행 현황 레이어도 새로 만든다 (도로 아래에 깔리지 않게)', () => {
  assert.match(extractFunction('renderSectorRoads'), /clearSectorCoverageLayers\(\);\s*\r?\n\s*renderSectorCoverage\(\);/);
});

/* ── loadXlsx ── */

function makeXlsxApp(){
  const scripts = [];
  const src = `
    const XLSX_SRC = 'x.js';
    let xlsxLoading = null;
    const document = {
      createElement(){ const s = { remove(){ s.removed = true; } }; return s; },
      head: { appendChild(s){ __scripts.push(s); } },
    };
    ${extractFunction('loadXlsx')}
    this.api = { loadXlsx, define(){ this.XLSX = { ok: 1 }; globalThis.XLSX = { ok: 1 }; } };`;
  const ctx = { __scripts: scripts, Promise };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return { api: ctx.api, scripts, ctx };
}

test('loadXlsx: 한 번만 받고, 실패하면 다음 호출에서 다시 받는다', async () => {
  const { api, scripts, ctx } = makeXlsxApp();
  const p1 = api.loadXlsx(), p2 = api.loadXlsx();
  assert.strictEqual(scripts.length, 1, '동시에 불러도 한 번');
  assert.strictEqual(scripts[0].async, true);
  scripts[0].onerror();
  assert.strictEqual(await p1, null);
  assert.strictEqual(await p2, null);
  assert.strictEqual(scripts[0].removed, true);
  const p3 = api.loadXlsx();
  assert.strictEqual(scripts.length, 2, '실패 뒤 다시 받는다');
  ctx.XLSX = { ok: 1 };
  scripts[1].onload();
  assert.deepStrictEqual(await p3, { ok: 1 });
  await api.loadXlsx();
  assert.strictEqual(scripts.length, 2, '받은 뒤에는 다시 받지 않는다');
});

test('엑셀 라이브러리를 첫 화면 전에 받지 않는다 — 입장 뒤 미리 받아 둔다', () => {
  assert.doesNotMatch(HTML, /<script src="https:\/\/cdn\.sheetjs\.com/);
  assert.match(extractFunction('enterApp'), /setTimeout\(loadXlsx, XLSX_PRELOAD_DELAY_MS\)/);
});
