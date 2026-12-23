/*
 * 회전 안내 누락 — 원인별 회귀 테스트
 * 실행: node --test tests/*.test.js     (전체 점검 보고서: node tools/turn_audit.js)
 *
 * 2026-10 점검에서 확인된 웹앱 원인
 *   ① 0·203 "도착지 건너편"(경유지 표식)을 안내 지점으로 남겨, 바로 뒤 실제 회전의 카드·500/200/100m 음성을 가렸다
 *   ② 117·118(분기점 오른쪽·왼쪽)을 "계속 진행", 123(지하차도 옆길)을 "지하차도 진입", 18 을 "11시 방향 좌회전"으로 표시
 *   ③ 거리가 앞 지점보다 작게 저장된 지점(같은 곳을 두 번 지나는 경로 3곳)을 '이미 지난 지점'으로 건너뜀
 *   ④ 진행 대응이 '가까운 꼭짓점'이라, 갔다가 되돌아오는 길에서 반대 방향 통과 지점으로 진행 거리가 뛰어
 *      그 사이 회전이 모두 빠짐 (GN-M-BASE-10 1.2km ↔ 6.2km, GN-M-BASE-01 2.1km ↔ 7.1km)
 *   ⑤ 긴 직선 선분(최장 338m) 가운데에서 꼭짓점과 100m 넘게 떨어져 '경로 이탈'로 보고 음성을 막음
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');

const ROOT = path.join(__dirname, '..');
const HTML = fs.readFileSync(path.join(ROOT, 'index.html'), 'utf8');
const ROUTES = JSON.parse(fs.readFileSync(path.join(ROOT, 'routes.json'), 'utf8'));
const KT = fs.readFileSync(path.join(ROOT, 'android/app/src/main/kotlin/com/navapp/auto/nav/TurnSteps.kt'), 'utf8');
const { audit, makeSandbox } = require('../tools/turn_audit.js');

const sb = makeSandbox(HTML);
const R = 6371000, rad = x => x * Math.PI / 180;
const hv = (a, b) => {
  const dLat = rad(b[0] - a[0]), dLng = rad(b[1] - a[1]);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a[0])) * Math.cos(rad(b[0])) * Math.sin(dLng / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
};

/* ── 전체 점검 ── */

test('강남 고정경로 56구간 전체 주행 재생 — 화면·음성 모두 회전 안내가 빠지지 않는다', () => {
  const r = audit(HTML, ROUTES);
  assert.strictEqual(r.legs, 56);   // 42 + HD 교차로·바깥차선 14
  const bad = r.issues.filter(x => ['SCREEN_MISSING', 'VOICE_MISSING', 'VOICE_LATE', 'SCREEN_NO_DIRECTION'].includes(x.kind));
  assert.deepStrictEqual(bad.map(x => `${x.kind} ${x.legId} ${x.atM}m ${x.detail}`), []);
});

/* ── ① 비안내 표식 ── */

test('0·203 "도착지 건너편"과 정보 표식은 안내 지점이 아니다', () => {
  const steps = sb.normalizeFixedRoute(ROUTES.fixedRoutes['GN-L-BASE-06']).steps.filter(sb.isActionable);
  assert.ok(steps.every(s => ![0, 203].includes(s.turnType)), '도착지 건너편이 남아 있다');
  for (const t of [0, 203, 200, 11, 122, 211, 184, 233]) {
    assert.strictEqual(sb.isActionable({ turnType: t, label: 'x' }), false, String(t));
  }
  assert.strictEqual(sb.isActionable({ turnType: 201, label: '목적지 도착' }), true);
});

/* ── ② 코드 → 문구 ── */

test('분기점·지하차도 옆길·시계 방향 코드가 TMAP 문구와 같은 방향으로 표시된다', () => {
  const pick = (id, i) => sb.normalizeFixedRoute(ROUTES.fixedRoutes[id]).steps.find(s => s.desc === ROUTES.fixedRoutes[id].steps[i].desc);
  assert.strictEqual(pick('GN-L-BASE-10', 3).label, '오른쪽 방향');    // desc "분기점에서 오른쪽 방향 후 …" (예전 "계속 진행")
  assert.strictEqual(pick('GN-M-BASE-02', 0).label, '왼쪽 방향');      // 118
  assert.strictEqual(pick('GN-L-BASE-06', 3).label, '지하차도 옆길');  // 123 desc "…지하차도옆 후…" (예전 "지하차도 진입")
  assert.strictEqual(pick('GN-RING-BASE-01', 0).label, '2시 방향 우회전'); // 18
  assert.strictEqual(pick('GN-L-BASE-11', 8).label, '지하차도 진입');  // 119 (예전 "계속 진행")
});

test('표에 없는 코드는 desc 의 동작만 보여 주고 음성으로 말하지 않는다 (Android 와 같다)', () => {
  const s = sb.normalizeFixedRoute({ coords: [[37.5, 127.0], [37.51, 127.0]],
    steps: [{ lat: 37.505, lng: 127.0, turnType: 777, label: '계속 진행', desc: '강남역에서 한남대교 방면으로 회전 교차로 진출 후 강남대로를 따라 50m 이동', atMeters: 555 }] }).steps[0];
  assert.strictEqual(s.label, '회전 교차로 진출');
  assert.strictEqual(s.voiced, false);
});

test('웹 코드표(TURN_TYPE·NOT_A_TURN)가 Android TurnMapper 와 같다', () => {
  // Android: "12 -> TurnSpec(ManeuverType.TURN_NORMAL_LEFT, "좌회전", true)"
  const kt = {};
  for (const m of KT.matchAll(/^\s+(\d+) -> TurnSpec\([^,]+(?:\([^)]*\))?[^"]*"([^"]+)"/gm)) kt[m[1]] = m[2];
  const web = {};
  const tt = HTML.match(/const TURN_TYPE = \{([\s\S]*?)\n\};/)[1];
  for (const m of tt.matchAll(/(\d+)\s*:\s*\{[^}]*text:'([^']+)'/g)) web[m[1]] = m[2];
  delete web[11]; delete web[200];     // 둘 다 '안내 아님' 쪽에서 비교
  delete web[201]; delete kt[201];     // 목적지 문구는 화면마다 다르다 (웹 "목적지 도착" / 차량 "목적지")
  assert.deepStrictEqual(web, kt);
  const ktNot = KT.match(/val NOT_A_TURN = setOf\(([^)]+)\)/)[1].split(',').map(x => Number(x.trim())).sort((a, b) => a - b);
  const webNot = HTML.match(/const NOT_A_TURN = new Set\(\[([^\]]+)\]\)/)[1].split(',').map(x => Number(x.trim())).sort((a, b) => a - b);
  assert.deepStrictEqual(webNot, ktNot);
});

/* ── ③ 거리 순서 ── */

test('거리가 거꾸로 저장된 3곳 — 건너뛰지 않고 경로 순서 자리로 옮긴다', () => {
  for (const [id, idx, type] of [['GN-M-BASE-08', 9, 12], ['GN-RING-BASE-05', 4, 13]]){
    const raw = ROUTES.fixedRoutes[id].steps;
    assert.ok(raw[idx].atMeters < raw[idx - 1].atMeters, id + ' 데이터가 바뀌었다');
    const steps = sb.normalizeFixedRoute(ROUTES.fixedRoutes[id]).steps;
    for (let i = 1; i < steps.length; i++) assert.ok(steps[i].atMeters >= steps[i - 1].atMeters - 1, id + ' 순서');
    const moved = steps.find(s => s.desc === raw[idx].desc && s.turnType === type);
    assert.ok(moved, id + ' 회전이 빠졌다');
    assert.ok(moved.atMeters > raw[idx - 1].atMeters, `${id} ${moved.atMeters} > ${raw[idx - 1].atMeters}`);
  }
});

/* ── ④ 진행 대응 ── */

/** 경로 m 지점 좌표와 진행 방향 */
function along(coords, m){
  let acc = 0;
  for (let i = 1; i < coords.length; i++){
    const d = hv(coords[i - 1], coords[i]);
    if (acc + d >= m){
      const t = (m - acc) / (d || 1), a = coords[i - 1], b = coords[i];
      const y = Math.sin(rad(b[1] - a[1])) * Math.cos(rad(b[0]));
      const x = Math.cos(rad(a[0])) * Math.sin(rad(b[0])) - Math.sin(rad(a[0])) * Math.cos(rad(b[0])) * Math.cos(rad(b[1] - a[1]));
      return { p: [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t], course: (Math.atan2(y, x) * 180 / Math.PI + 360) % 360 };
    }
    acc += d;
  }
  return { p: coords[coords.length - 1], course: null };
}

for (const [id, upto] of [['GN-M-BASE-10', 2400], ['GN-M-BASE-01', 2600]]){
  test(`갔다가 되돌아오는 길(${id}) — 반대 방향 통과 지점으로 진행 거리가 뛰지 않는다`, () => {
    const f = sb.normalizeFixedRoute(ROUTES.fixedRoutes[id]);
    sb.start(f);
    for (let m = 0; m <= upto; m += 12){
      const a = along(f.coords, m);
      sb.step(a.p[0], a.p[1], a.course);
      assert.ok(Math.abs(sb.progress() - m) < 30, `${m}m 지점이 ${Math.round(sb.progress())}m 로 대응됨`);
    }
  });
}

test('방향을 모르는 측위(정차)도 진행 위치 근처에서만 찾는다 — 먼 통과 지점으로 뛰지 않는다', () => {
  const f = sb.normalizeFixedRoute(ROUTES.fixedRoutes['GN-M-BASE-10']);
  sb.start(f);
  for (let m = 0; m <= 1300; m += 12){ const a = along(f.coords, m); sb.step(a.p[0], a.p[1], null); }
  assert.ok(Math.abs(sb.progress() - 1296) < 40, String(sb.progress()));
});

/* ── ⑤ 긴 선분 ── */

test('긴 직선 선분 가운데에서도 경로 위로 본다 (꼭짓점까지 거리가 아니라 선분까지 거리)', () => {
  // 고정경로에서 가장 긴 선분을 찾아 그 가운데에 차를 둔다
  let best = null;
  for (const [id, f] of Object.entries(ROUTES.fixedRoutes)){
    let acc = 0;
    for (let i = 1; i < f.coords.length; i++){
      const d = hv(f.coords[i - 1], f.coords[i]);
      if (!best || d > best.d) best = { id, d, mid: acc + d / 2 };
      acc += d;
    }
  }
  assert.ok(best.d > 300, '가장 긴 선분 ' + best.d.toFixed(0) + 'm');
  const f = sb.normalizeFixedRoute(ROUTES.fixedRoutes[best.id]);
  sb.start(f);
  for (let m = Math.max(0, best.mid - 200); m <= best.mid; m += 12){
    const a = along(f.coords, m); sb.step(a.p[0], a.p[1], a.course);
  }
  assert.ok(Math.abs(sb.progress() - best.mid) < 15, `진행 ${sb.progress().toFixed(0)} vs ${best.mid.toFixed(0)}`);
  assert.ok(sb.lastDistance() < 5, '선분 위인데 ' + sb.lastDistance() + 'm 로 봤다 (이탈 기준 100m)');
});
