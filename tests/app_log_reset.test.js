/*
 * 앱 안 주행기록 — 입장부터 쌓고, 드라이브에 올라가면 초기화한다
 * 실행: node --test tests/*.test.js
 *
 * index.html 의 downloadTodayLog / deleteTripEntriesUpTo 를 잘라 와서 돌린다.
 * IndexedDB 는 없는 환경이라 localStorage 대체 경로로 확인한다 (지우는 범위 규칙은 같다).
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const HTML = fs.readFileSync(path.join(__dirname, '..', 'index.html'), 'utf8');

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

const FUNCS = ['downloadTodayLog', 'deleteTripEntriesUpTo', 'getAllTripEntries', 'countAllTripEntries', 'addTripEntry',
               'appLogStore', 'appSave', 'gnssLogCols', 'posSrcCols', 'appEventSheet', 'appendEventSheet',
               'tripLogFileName', 'tripLogFileStem', 'safeFileNamePart', 'vehicleFileLabel', 'driveContentLabel', 'kstParts', 'isSectorScenario'];
const NAME_CONSTS = ['TRIP_LOG_DEFAULT_LABEL', 'TRIP_LOG_RECOMMENDED_LABEL', 'PROJECT_EMPTY_REGION', 'COURSE_SHORT_NAMES']
  .map(n => { const m = HTML.match(new RegExp('const ' + n + ' = [^\n]*')); assert.ok(m, n); return m[0]; });

/**
 * native: true 이면 Android 저장소(NavApp.logAppend …)가 있는 앱 — 기록은 app.native 에 쌓인다.
 * 아니면 옛 앱처럼 IndexedDB(여기서는 localStorage 대체 경로)를 쓴다.
 */
function makeApp(rows, { native = false, named = false, loc = '강남', scKey = 'a', eventSheet = null } = {}){
  const app = { posts: [], store: { log: native ? [] : rows }, alerts: 0, native: native ? rows.map(r => JSON.stringify(r)) : null, named, loc, scKey,
                eventSheet, sheets: [], eventAsked: [] };
  const src = `
    const APP_MODE = true;
    const pendingTripExports = new Map();
    const NAV_APP = __app.native ? {
      post(){},
      logAppend(j){ __app.native.push(j); return true; },
      logAll(){ return '[' + __app.native.slice().sort((a, b) => JSON.parse(a)._id.localeCompare(JSON.parse(b)._id)).join(',') + ']'; },
      logCount(){ return __app.native.length; },
      logDeleteUpTo(u){ const n = __app.native.length; __app.native = __app.native.filter(j => JSON.parse(j)._id > u); return n - __app.native.length; },
      ...(__app.named ? { namedTripLog(){ return true; } } : {}),
      ...(__app.eventSheet !== null ? { eventSheetFor(v){ __app.eventAsked.push(v); return __app.eventSheet; } } : {}),
    } : null;
    const APP_NAMED_TRIP_LOG = !!(NAV_APP && typeof NAV_APP.namedTripLog === 'function');
    ${NAME_CONSTS.join('\n')}
    const SCENARIOS = { 강남: { a: { name: 'ㄹ자 그리드', legs: [] }, g: { name: '삼성동', legs: [], sector: [[0,0],[0,1],[1,1]] } } };
    const loc = __app.loc, scKey = __app.scKey;
    const K = { log: 'log' };
    function lsGet(k, d){ return __app.store[k] === undefined ? d : __app.store[k]; }
    function lsSet(k, v){ __app.store[k] = v; }
    function openTripDB(){ return Promise.reject(new Error('IndexedDB 미지원')); }
    function appPost(type, payload){ __app.posts.push([type, payload]); }
    function todayKey(){ return '2026-10-10'; }
    const IN_KAKAO = false;
    function getTripEntriesByDate(){ throw new Error('앱에서는 날짜별로 읽지 않는다'); }
    function alert(){ __app.alerts++; }
    const sessionStorage = { getItem(){ return '09:00'; } };
    const vehicle = '토레스 2호차', user = '홍길동';
    const GNSS_LOG_HEADERS = [];
    const XLSX = { utils: { aoa_to_sheet(a){ __app.aoa = a; return {}; }, book_new(){ return {}; }, book_append_sheet(wb, ws, name){ __app.sheets.push(name); } },
                   write(){ return 'QUJD'; } };
    const IDBKeyRange = { upperBound(v){ return v; } };
    ${FUNCS.map(extractFunction).join('\n')}
    __app.api = { downloadTodayLog, deleteTripEntriesUpTo, addTripEntry, countAllTripEntries };
  `;
  vm.runInNewContext(src, { __app: app, JSON, String, Object, Promise, Date, console, Error });
  return app;
}

const row = (id, date, time) => ({ _id: id, type: 'gps', date, time, pos: '37.5, 127.0' });

test('자동 전달은 GPS 기록을 초기화하지 않고 업로드한다', async () => {
  const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01')]);
  await app.api.downloadTodayLog({ preserve: true });
  const [, data] = app.posts[0];
  assert.equal(data.tripLog, true);
  assert.equal(data.resetUpTo, '');
  assert.equal(app.store.log.length, 1);
});

test('앱 안: 엑셀은 날짜와 무관하게 마지막 초기화 이후 기록 전부, 기록 순서대로', async () => {
  const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01'), row('1760099990001_a', '2026-10-09', '23:59:50')]);
  await app.api.downloadTodayLog();
  const [type, d] = app.posts[0];
  assert.strictEqual(type, 'save');
  assert.match(d.name, /^주행기록_2026-10-10_\d{4}\.xlsx$/);   // 시각이 붙어 드라이브에서 덮어쓰지 않는다
  assert.strictEqual(d.resetUpTo, '');                          // 승인 전에는 자동 초기화하지 않는다
  assert.ok(d.confirmExportId);
  assert.strictEqual(d.vehicle, '토레스 2호차');                  // 드라이브 폴더 = 입장한 차량
  const dataRows = app.aoa.slice(3);
  assert.deepStrictEqual([...dataRows.map(r => r[1])], ['2026-10-09', '2026-10-10']);
});

test('앱 안: 기록이 없으면 알림 창 대신 앱에 알린다 (차량 화면에 표시)', async () => {
  const app = makeApp([]);
  await app.api.downloadTodayLog();
  assert.strictEqual(app.alerts, 0);
  assert.strictEqual(app.posts[0][1].empty, true);
});

test('드라이브에 올라간 뒤 초기화 — 올리는 사이 새로 쌓인 기록은 남긴다', async () => {
  const app = makeApp([row('1760100000001_a'), row('1760100000002_b'), row('1760100000105_c')]);
  await app.api.deleteTripEntriesUpTo('1760100000002_b');
  assert.deepStrictEqual([...app.store.log.map(r => r._id)], ['1760100000105_c']);
});

test('Android 저장소가 있으면 IndexedDB 대신 거기에 쌓고 읽는다 (화면이 꺼져도 멈추지 않게)', async () => {
  const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01'), row('1760099990001_a', '2026-10-09', '23:59:50')], { native: true });
  await app.api.addTripEntry(row('1760100000300_c', '2026-10-10', '00:00:03'));
  assert.strictEqual(await app.api.countAllTripEntries(), 3);
  assert.strictEqual(app.store.log.length, 0);                    // IndexedDB(대체 경로)에는 안 들어간다
  await app.api.downloadTodayLog();
  const d = app.posts[0][1];
  assert.strictEqual(d.resetUpTo, '');
  assert.deepStrictEqual([...app.aoa.slice(3).map(r => r[2])], ['23:59:50', '00:00:01', '00:00:03']);
});

test('Android 저장소 — 업로드 확인 뒤 upTo 까지만 지운다', async () => {
  const app = makeApp([row('1760100000001_a'), row('1760100000002_b'), row('1760100000105_c')], { native: true });
  await app.api.deleteTripEntriesUpTo('1760100000002_b');
  assert.deepStrictEqual(app.native.map(j => JSON.parse(j)._id), ['1760100000105_c']);
});

test('새 이름을 아는 APK: 3호차_YYYYMMDD_주행내용.xlsx + tripLog 표시 (드라이브 업로드·초기화는 그대로)', async () => {
  const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01')], { native: true, named: true });
  await app.api.downloadTodayLog();
  const [type, d] = app.posts[0];
  assert.strictEqual(type, 'save');
  assert.match(d.name, /^토레스2호차_\d{8}_강남ㄹ\.xlsx$/);
  assert.strictEqual(d.tripLog, true);
  assert.strictEqual(d.resetUpTo, '');
  assert.strictEqual(d.vehicle, '토레스 2호차');
});

test('새 이름을 아는 APK: 자유주행 구역이면 동네 이름, 기록이 없을 때 알림에도 같은 이름', async () => {
  const app = makeApp([], { native: true, named: true, scKey: 'g' });
  await app.api.downloadTodayLog();
  assert.match(app.posts[0][1].name, /^토레스2호차_\d{8}_삼성동\.xlsx$/);
  assert.strictEqual(app.posts[0][1].empty, true);
});

test('예전 APK(namedTripLog 없음)에는 예전 이름 그대로 — 이름으로 드라이브 업로드를 정하므로', async () => {
  const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01')], { native: true });
  await app.api.downloadTodayLog();
  assert.match(app.posts[0][1].name, /^주행기록_2026-10-10_\d{4}\.xlsx$/);
});

// ── 📍 운전자 이벤트 시트 (앱 EventStore.sheetFor 가 만든 것을 그대로 붙인다) ──
const EVENT_SHEET = JSON.stringify({ name: '이벤트', ids: ['ev_1', 'ev_2'], cols: [6, 26],
  rows: [['차량', '토레스 2호차'], [], ['번호', '기록 ID', '날짜', '시각', 'GPS위치', '차량속도(km/h)', '말한 내용', '음성 파일', '변환 상태']] });

test('📍 이벤트가 있으면 같은 엑셀에 이벤트 시트를 붙이고, 올릴 이벤트 ID 를 앱에 넘긴다', async () => {
  const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01')], { native: true, named: true, eventSheet: EVENT_SHEET });
  await app.api.downloadTodayLog();
  assert.deepStrictEqual(app.sheets, ['주행기록', '이벤트']);
  assert.deepStrictEqual(app.eventAsked, ['토레스 2호차']);            // 지금 차량 것만
  assert.deepStrictEqual([...app.posts[0][1].eventIds], ['ev_1', 'ev_2']);
});

test('📍 GPS 기록이 없어도 이벤트만 있으면 엑셀을 만든다', async () => {
  const app = makeApp([], { native: true, named: true, eventSheet: EVENT_SHEET });
  await app.api.downloadTodayLog();
  assert.notStrictEqual(app.posts[0][1].empty, true);
  assert.deepStrictEqual(app.sheets, ['주행기록', '이벤트']);
});

test('📍 이벤트가 없거나(빈 문자열) 예전 APK 면 시트를 붙이지 않는다', async () => {
  for (const eventSheet of ['', null]){
    const app = makeApp([row('1760100000002_b', '2026-10-10', '00:00:01')], { native: true, named: true, eventSheet });
    await app.api.downloadTodayLog();
    assert.deepStrictEqual(app.sheets, ['주행기록']);
    assert.deepStrictEqual([...app.posts[0][1].eventIds], []);
  }
});
