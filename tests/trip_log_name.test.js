/*
 * 주행기록 엑셀 파일 이름 — <차종><n>호차_YYYYMMDD_<주행 내용>.xlsx
 * 실행: node --test tests/*.test.js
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
const extractConst = n => { const m = HTML.match(new RegExp('const ' + n + ' = [^\\r\\n]*')); assert.ok(m, n); return m[0]; };

const SCENARIOS = {
  강남: { a: { name: 'ㄹ자 그리드', legs: [] }, b: { name: 'M자 그리드', legs: [] }, c: { name: '링', legs: [] },
          d: { name: '링 역방향(우회전 위주)', legs: [] }, g: { name: '삼성동', legs: [], sector: [[0, 0], [0, 1], [1, 1]] },
          x: { name: '새 코스: A/B', legs: [] }, y: { legs: [] } },
  시흥: { f: { name: '정왕2,3동', legs: [], sector: [[0, 0], [0, 1], [1, 1]] }, P: { name: '📌 확정 v1', locked: true, legs: [] } },
  미정: { P: { name: '📌 확정 v1', locked: true, legs: [] } },
};

/** appMode·named: 앱 안(APK)·새 이름을 아는 APK */
function makeNamer({ vehicle = '토레스 3호차', loc = '강남', scKey = 'a', appMode = false, named = false } = {}){
  const src = `
    const APP_MODE = ${appMode};
    const APP_NAMED_TRIP_LOG = ${appMode && named};
    ${extractConst('TRIP_LOG_DEFAULT_LABEL')}
    ${extractConst('TRIP_LOG_RECOMMENDED_LABEL')}
    ${extractConst('PROJECT_EMPTY_REGION')}
    ${extractConst('COURSE_SHORT_NAMES')}
    const SCENARIOS = __sc;
    const vehicle = __v, loc = __loc, scKey = __key;
    ${['kstParts', 'todayKey', 'isSectorScenario', 'safeFileNamePart', 'vehicleFileLabel', 'driveContentLabel', 'tripLogFileName', 'tripLogFileStem', 'tripLogFilePrefix']
      .map(extractFunction).join('\n')}
    this.api = { tripLogFileName, tripLogFilePrefix, safeFileNamePart, vehicleFileLabel, driveContentLabel };
  `;
  const ctx = { __sc: SCENARIOS, __v: vehicle, __loc: loc, __key: scKey, String, Array, Date };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return ctx.api;
}

// 2026-10-27 15:30 KST
const AT = new Date(Date.parse('2026-10-27T15:30:00+09:00'));

test('예시 그대로 — 토레스3호차_20261027_삼성동.xlsx / 토레스3호차_20261027_강남ㄹ.xlsx', () => {
  assert.strictEqual(makeNamer({ scKey: 'g' }).tripLogFileName('xlsx', AT), '토레스3호차_20261027_삼성동.xlsx');
  assert.strictEqual(makeNamer({ scKey: 'a' }).tripLogFileName('xlsx', AT), '토레스3호차_20261027_강남ㄹ.xlsx');
});

test('코스 짧은 이름 — ㄹ·M·링·링역방향, 표에 없는 코스는 전체 이름(못 쓰는 문자·공백 제거)', () => {
  const label = scKey => makeNamer({ scKey }).driveContentLabel();
  assert.strictEqual(label('b'), '강남M');
  assert.strictEqual(label('c'), '강남링');
  assert.strictEqual(label('d'), '강남링역방향');
  assert.strictEqual(label('x'), '강남새코스AB');
  assert.strictEqual(makeNamer({ loc: '시흥', scKey: 'f' }).driveContentLabel(), '정왕2,3동');
});

test('주행 내용을 모르면 추측하지 않고 주행기록', () => {
  assert.strictEqual(makeNamer({ scKey: 'y' }).driveContentLabel(), '주행기록', '이름 없는 시나리오');
  assert.strictEqual(makeNamer({ scKey: 'zz' }).driveContentLabel(), '주행기록', '없는 시나리오');
  assert.strictEqual(makeNamer({ loc: '없는곳' }).driveContentLabel(), '주행기록');
});

test('차량 — 고른 값에서 차종+n호차, 번호가 없으면 고른 값(안전한 문자만), 비어 있으면 빼고 이어 붙인다', () => {
  const n = makeNamer();
  assert.strictEqual(n.vehicleFileLabel('토레스 12호차'), '토레스12호차');
  assert.strictEqual(n.vehicleFileLabel('아이오닉 1호차'), '아이오닉1호차');   // 같은 번호 토레스와 이름이 겹치지 않는다
  assert.strictEqual(n.vehicleFileLabel('3호차'), '토레스3호차');             // 차종 없는 예전 값은 토레스
  assert.strictEqual(n.vehicleFileLabel('시험 차량/A'), '시험차량A');
  assert.strictEqual(makeNamer({ vehicle: '' }).tripLogFileName('xlsx', AT), '20261027_강남ㄹ.xlsx');
});

test('날짜는 한국시간 — 기기 시간대가 달라도 KST 날짜 (KST 00:30 = UTC 전날 15:30)', () => {
  const justAfterMidnight = new Date(Date.parse('2026-10-28T00:30:00+09:00'));
  assert.strictEqual(makeNamer().tripLogFileName('xlsx', justAfterMidnight), '토레스3호차_20261028_강남ㄹ.xlsx');
});

test('파일 이름에 못 쓰는 문자는 뺀다', () => {
  const n = makeNamer();
  assert.strictEqual(n.safeFileNamePart('a\\b/c:d*e?f"g<h>i|j\u0001 k'), 'abcdefghijk');
  assert.strictEqual(n.safeFileNamePart('..숨김.'), '숨김');
});

test('CSV 로 바꿔 내보내도 같은 이름에 확장자만 csv', () => {
  assert.strictEqual(makeNamer({ scKey: 'g' }).tripLogFileName('csv', AT), '토레스3호차_20261027_삼성동.csv');
});

test('앱: 새 이름을 아는 APK 는 새 이름, 예전 APK 는 예전 이름(주행기록_날짜_시각)', () => {
  assert.strictEqual(makeNamer({ appMode: true, named: true, scKey: 'g' }).tripLogFileName('xlsx', AT), '토레스3호차_20261027_삼성동.xlsx');
  assert.match(makeNamer({ appMode: true, named: false }).tripLogFileName('xlsx', AT), /^주행기록_\d{4}-\d{2}-\d{2}_\d{4}\.xlsx$/);
});

test('주행 결과 gpsSource.expectedFileNamePrefix — 예상 엑셀 이름의 확장자 없는 부분, 예전 APK 는 주행기록_', () => {
  const web = makeNamer({ scKey: 'g' });
  assert.strictEqual(web.tripLogFilePrefix(AT), '토레스3호차_20261027_삼성동');
  assert.ok(web.tripLogFileName('xlsx', AT).startsWith(web.tripLogFilePrefix(AT)));
  assert.ok('토레스3호차_20261027_삼성동 (2).xlsx'.startsWith(web.tripLogFilePrefix(AT)), '드라이브가 (2) 를 붙여도 앞부분은 같다');
  assert.strictEqual(makeNamer({ appMode: true, named: true }).tripLogFilePrefix(AT), '토레스3호차_20261027_강남ㄹ');
  const old = makeNamer({ appMode: true, named: false });
  assert.strictEqual(old.tripLogFilePrefix(AT), '주행기록_');
  assert.ok(old.tripLogFileName('xlsx', AT).startsWith(old.tripLogFilePrefix(AT)));
  assert.match(extractFunction('buildDriveResult'), /expectedFileNamePrefix: tripLogFilePrefix\(now\)/);
});

test('확정 경로(📌) — 그림 기호는 파일 이름에서 뺀다', () => {
  const n = makeNamer();
  assert.strictEqual(n.safeFileNamePart('📌 확정 v3'), '확정v3');
  assert.strictEqual(n.safeFileNamePart('강남 ⭐️ 코스🚗'), '강남코스');
  assert.strictEqual(n.safeFileNamePart('정왕2,3동'), '정왕2,3동', '한글·숫자·쉼표는 그대로');
});

test('확정 경로(추천 계획) — 추천주행, 지역 미정이면 지역을 빼고 아이오닉1호차_20261221_추천주행', () => {
  assert.strictEqual(makeNamer({ vehicle: '아이오닉 1호차', loc: '미정', scKey: 'P' }).tripLogFileName('xlsx', AT), '아이오닉1호차_20261027_추천주행.xlsx');
  assert.strictEqual(makeNamer({ loc: '시흥', scKey: 'P' }).driveContentLabel(), '시흥추천주행');
});

test('배선 — 엑셀과 빈 기록 알림은 같은 이름 규칙, 앱에는 tripLog 표시', () => {
  const dl = extractFunction('downloadTodayLog');
  assert.match(dl, /XLSX\.writeFile\(wb, tripLogFileName\('xlsx'\)\)/);
  assert.match(dl, /appSave\(tripLogFileName\('xlsx'\),[\s\S]*tripLog: true,[\s\S]*kakaoSessions:[^}]*\}\)/);
  assert.doesNotMatch(dl, /tripLogFileName\('csv'\)/);
  assert.match(dl, /empty: true, name: tripLogFileName\('xlsx'\)/);
  assert.doesNotMatch(dl, /'주행기록_' \+/);
  assert.match(HTML, /const APP_NAMED_TRIP_LOG = APP_MODE && typeof NAV_APP\.namedTripLog === 'function';/);
  const kt = fs.readFileSync(path.join(ROOT, 'android/app/src/main/kotlin/com/navapp/auto/phone/WebActivity.kt'), 'utf8');
  assert.match(kt, /@JavascriptInterface fun namedTripLog\(\): Boolean = true/);
  assert.match(kt, /val drive = d\.optBoolean\("tripLog"\) \|\| name\.startsWith\("주행기록_"\) \|\| test/);
});
