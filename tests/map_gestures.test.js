/*
 * 지도 손 조작 — 한 손가락 이동 · 두 손가락 확대/축소만 (회전 없음)
 * 실행: node --test tests/*.test.js
 *
 * index.html 의 createMapGestures(상태 기계)를 가짜 카메라 위에서 돌린다.
 * 가짜 카메라: 화면 점 p 의 세계 좌표 = center + (p - 화면가운데) / 2^zoom  (북쪽 위 평면)
 * 실제 손가락·SDK 동작은 기기에서만 확인할 수 있다 — README 의 수동 확인 절차 참고.
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.join(__dirname, '..');
const HTML = fs.readFileSync(path.join(ROOT, 'index.html'), 'utf8');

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

const W = 400, H = 800, C = { x: W / 2, y: H / 2 };

function makeRig(){
  const cam = { cx: 1000, cy: 1000, zoom: 15 };
  const log = { zoomAt: 0, moveTo: 0, begin: 0, end: 0, touch: 0 };
  const scale = () => Math.pow(2, cam.zoom - 15);
  const adapter = {
    point: t => ({ x: t.clientX, y: t.clientY }),
    inMap: t => t.inMap !== false,
    zoom: () => cam.zoom,
    toLL: p => ({ x: cam.cx + (p.x - C.x) / scale(), y: cam.cy + (p.y - C.y) / scale() }),
    zoomAt: (z, ll, px) => { log.zoomAt++; cam.zoom = z; cam.cx = ll.x - (px.x - C.x) / scale(); cam.cy = ll.y - (px.y - C.y) / scale(); },
    moveTo: (ll, px) => { log.moveTo++; cam.cx = ll.x - (px.x - C.x) / scale(); cam.cy = ll.y - (px.y - C.y) / scale(); },
    begin: () => { log.begin++; }, end: () => { log.end++; }, touch: () => { log.touch++; },
  };
  const ctx = { Math };
  vm.createContext(ctx);
  vm.runInContext(`${extractConst('PINCH_START_RATIO')}\n${extractFunction('createMapGestures')}\nthis.g = createMapGestures(__a);`,
    Object.assign(ctx, { __a: adapter }));
  const g = ctx.g;
  const T = (x, y, extra) => Object.assign({ clientX: x, clientY: y }, extra || {});
  const ev = (...touches) => ({ touches });
  /** 화면 점 p 아래 세계 좌표 */
  const under = p => adapter.toLL(p);
  return { g, cam, log, T, ev, under };
}

const near = (a, b, eps, msg) => assert.ok(Math.abs(a - b) < (eps || 1e-6), (msg || '') + ` ${a} vs ${b}`);

test('한 손가락 — 이 처리기는 맡지 않는다 (SDK 가 끌기를 한다)', () => {
  const { g, log, T, ev } = makeRig();
  assert.strictEqual(g.onStart(ev(T(100, 100))), false);
  assert.strictEqual(g.onMove(ev(T(150, 120))), false);
  assert.strictEqual(g.onEnd(ev()), false);
  assert.strictEqual(log.zoomAt + log.moveTo + log.begin, 0);
});

test('두 손가락 벌리기 — 확대, 두 손가락 시작 가운데 지점은 화면에서 움직이지 않는다', () => {
  const { g, cam, T, ev, under } = makeRig();
  const mid = { x: 200, y: 300 };
  const pivot = under(mid);
  assert.strictEqual(g.onStart(ev(T(150, 300), T(250, 300))), true);
  g.onMove(ev(T(100, 300), T(300, 300)));          // 간격 100 → 200 : 두 배
  near(cam.zoom, 16, 1e-9, '배율 +1');
  const now = under(mid);
  near(now.x, pivot.x, 1e-9); near(now.y, pivot.y, 1e-9);
  g.onEnd(ev());
  assert.strictEqual(g.active, false);
});

test('두 손가락 모으기 — 축소', () => {
  const { g, cam, T, ev } = makeRig();
  g.onStart(ev(T(100, 300), T(300, 300)));
  g.onMove(ev(T(150, 300), T(250, 300)));          // 200 → 100
  near(cam.zoom, 14, 1e-9);
});

test('두 손가락 회전 — 지도는 돌지 않고 배율도 그대로 (간격이 같으면 아무 일도 없다)', () => {
  const { g, cam, log, T, ev } = makeRig();
  const before = { ...cam };
  g.onStart(ev(T(100, 400), T(300, 400)));         // 가로로 200
  for (let a = 0; a <= 90; a += 5){                // 가운데를 축으로 90° 돌린다
    const r = (a * Math.PI) / 180, dx = 100 * Math.cos(r), dy = 100 * Math.sin(r);
    g.onMove(ev(T(200 - dx, 400 - dy), T(200 + dx, 400 + dy)));
  }
  assert.strictEqual(log.zoomAt, 0, '회전만으로는 확대·축소도 하지 않는다');
  assert.deepStrictEqual({ ...cam }, before);
  assert.ok(!/bearing|rotate/i.test(extractFunction('createMapGestures').replace(/\/\/.*$|\/\*[\s\S]*?\*\//gm, '')),
    '처리기는 지도 방향을 건드리는 코드를 갖지 않는다');
});

test('비틀면서 벌려도 확대만 된다 — 예전 SDK 처럼 회전 모드로 빠지지 않는다', () => {
  const { g, cam, T, ev, under } = makeRig();
  const pivot = under({ x: 200, y: 400 });
  g.onStart(ev(T(150, 400), T(250, 400)));
  // 처음부터 30° 비틀고 1.5배 벌린다 (SDK 는 회전 6°를 먼저 넘으면 회전만 했다)
  const r = Math.PI / 6, d = 75;
  g.onMove(ev(T(200 - d * Math.cos(r), 400 - d * Math.sin(r)), T(200 + d * Math.cos(r), 400 + d * Math.sin(r))));
  near(cam.zoom, 15 + Math.log2(1.5), 1e-9);
  const now = under({ x: 200, y: 400 });
  near(now.x, pivot.x, 1e-9); near(now.y, pivot.y, 1e-9);
});

test('두 손가락 동시 이동 — 지도가 끌려가지 않는다 (확대 중이어도 기준점은 처음 가운데)', () => {
  const { g, cam, log, T, ev, under } = makeRig();
  const before = { ...cam };
  g.onStart(ev(T(150, 300), T(250, 300)));
  g.onMove(ev(T(250, 500), T(350, 500)));          // 둘 다 (+100, +200) 평행 이동, 간격 그대로
  assert.deepStrictEqual({ ...cam }, before, '평행 이동만으로는 아무것도 바뀌지 않는다');
  assert.strictEqual(log.moveTo, 0);
  const pivot = under({ x: 200, y: 300 });
  g.onMove(ev(T(200, 500), T(400, 500)));          // 옮긴 자리에서 벌린다 (간격 200)
  near(cam.zoom, 16, 1e-9);
  const now = under({ x: 200, y: 300 });
  near(now.x, pivot.x, 1e-9, '기준점은 처음 두 손가락 가운데'); near(now.y, pivot.y, 1e-9);
});

test('미세한 떨림(3% 미만)은 확대·축소하지 않는다', () => {
  const { g, log, T, ev } = makeRig();
  g.onStart(ev(T(100, 300), T(300, 300)));
  g.onMove(ev(T(98, 300), T(303, 300)));           // 200 → 205 (2.5%)
  assert.strictEqual(log.zoomAt, 0);
});

test('두 손가락 → 한 손가락 — 그 순간 지도가 튀지 않고, 남은 손가락으로 이어서 끈다', () => {
  const { g, cam, T, ev, under } = makeRig();
  g.onStart(ev(T(150, 300), T(250, 300)));
  g.onMove(ev(T(100, 300), T(300, 300)));          // 확대
  const atLift = { ...cam };
  assert.strictEqual(g.onEnd(ev(T(300, 300))), true, '한 손가락이 남은 동안도 이 처리기가 맡는다');
  assert.deepStrictEqual({ ...cam }, atLift, '손가락을 떼는 순간 지도가 움직이면 안 된다');
  const grabbed = under({ x: 300, y: 300 });
  g.onMove(ev(T(330, 340)));                       // 남은 손가락을 (+30, +40)
  const now = under({ x: 330, y: 340 });
  near(now.x, grabbed.x, 1e-9, '잡은 지점이 손가락을 따라간다'); near(now.y, grabbed.y, 1e-9);
  near(cam.zoom, atLift.zoom, 1e-12, '끄는 동안 배율은 그대로');
  g.onEnd(ev());
  assert.strictEqual(g.active, false);
});

test('손을 떼면 그 상태에서 멈춘다 — 관성 이동·확대가 없다', () => {
  const { g, cam, log, T, ev } = makeRig();
  g.onStart(ev(T(150, 300), T(250, 300)));
  g.onMove(ev(T(120, 300), T(280, 300)));
  const last = { ...cam };
  g.onEnd(ev());
  assert.deepStrictEqual({ ...cam }, last);
  assert.strictEqual(log.end, 1);
  assert.strictEqual(g.onMove(ev(T(10, 10))), false, '끝난 뒤의 한 손가락 끌기는 다시 SDK 몫');
});

test('지도 밖(버튼·카드) 손가락이 섞이면 맡지 않는다', () => {
  const { g, T, ev } = makeRig();
  assert.strictEqual(g.onStart(ev(T(150, 300), T(250, 300, { inMap: false }))), false);
  assert.strictEqual(g.active, false);
});

test('조작 중에는 따라가기를 멈추도록 알린다 (GPS 가 지도를 끌고 가지 않게)', () => {
  const { g, log, T, ev } = makeRig();
  g.onStart(ev(T(150, 300), T(250, 300)));
  g.onMove(ev(T(100, 300), T(300, 300)));
  assert.ok(log.touch >= 2);
  assert.strictEqual(log.begin, 1, 'SDK 끌기·카메라 이동을 먼저 멈춘다');
});

/* ── 앱 배선 ── */

test('손가락 회전은 주행·편집 모두 꺼져 있다 — 헤딩업은 카메라 bearing 으로만', () => {
  const m = HTML.match(/const MAP_INTERACTIVE\s*=\s*(\{[^}]+\})/);
  assert.ok(m, 'MAP_INTERACTIVE 가 없습니다');
  assert.match(m[1], /rotate:\s*false/);
  assert.match(m[1], /pitch:\s*false/);
  assert.match(m[1], /touch:\s*true/, 'touch 를 끄면 한 손가락 이동도 꺼진다 (SDK 소스: pan && touch)');
  const calls = HTML.match(/setInteractive\([^)]*\)/g);
  assert.ok(calls.length >= 2);
  calls.forEach(c => assert.strictEqual(c, 'setInteractive(MAP_INTERACTIVE)', c));
  assert.match(extractFunction('initMap'), /installMapGestures\(\)/);
});

test('두 손가락 처리기 배선 — 창 capture 단계, SDK 보다 먼저, 맡은 이벤트는 SDK 로 보내지 않는다', () => {
  const body = extractFunction('installMapGestures');
  for (const t of ['touchstart', 'touchmove', 'touchend', 'touchcancel']){
    assert.match(body, new RegExp("addEventListener\\('" + t + "'"), t);
  }
  assert.match(body, /capture: true, passive: false/);
  assert.match(body, /stopPropagation\(\)/);
  assert.match(body, /dispatchEvent\(new Event\('blur'\)\)/, '진행 중인 SDK 끌기를 관성 없이 끝낸다');
  assert.match(body, /requestRenderFrame/, 'SDK 처리기처럼 그리기 직전에 카메라를 바꾼다');
  assert.match(body, /console\.warn\('지도 두 손가락 처리기를 달지 못함/, 'SDK 내부 API 가 없으면 기본 처리로 남는다');
});

test('조작 중에는 GPS 따라가기·화면 크기 변경이 카메라를 옮기지 않는다', () => {
  assert.match(extractFunction('onGps'), /followMode && Date\.now\(\) > followPauseUntil && !mapTouchActive && map/);
  assert.match(extractFunction('handleViewportChange'), /!mapTouchActive/);
  // 🎯 는 언제나 따라가기를 다시 켠다
  assert.match(extractFunction('recenterToMe'), /setFollow\(true\)/);
  assert.match(extractFunction('setFollow'), /followPauseUntil = 0/);
});
