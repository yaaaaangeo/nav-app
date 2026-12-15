/*
 * 자유주행 궤적 — 주간·야간 교대별 저장·복원 / 카카오톡 인앱 브라우저 → 외부 브라우저
 * 실행: node --test tests/*.test.js
 *
 * 주간 = 8~20시, 야간 = 20시~다음 날 8시 (KST). 같은 교대 안에서만 다시 불러오고,
 * 야간은 자정을 넘어도 같은 교대다. 다른 교대 궤적은 지금 지도에 이어 붙지 않는다.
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

/** 한국시간 'YYYY-MM-DDTHH:MM' → 밀리초 (기기 시간대와 무관) */
const kst = s => Date.parse(s + ':00+09:00');

const TRAIL_FUNCS = ['kstParts', 'lsGet', 'lsSet', 'trailShiftKST', 'trailShiftEndMs', 'promoteTrailRetentionNext',
  'trailEntryShift', 'trailEntryCurrent', 'loadSectorTrailStore',
  'pruneSectorTrailStore', 'syncTrailShift', 'saveSectorTrail', 'restoreSectorTrail', 'clearSectorTrail',
  'renderTrailRetentionState', 'closeTrailRetentionModal', 'saveTrailRetentionModal'];

function makeApp({ storage = new Map(), start = 8, end = 20 } = {}){
  const clock = { t: 0 };
  const removed = [];
  const toasts = [];
  const src = `
    let TRAIL_RETENTION_START_HOUR = ${start};
    let TRAIL_RETENTION_END_HOUR = ${end};
    let TRAIL_RETENTION_NEXT = null;
    const TRAIL_SAVE_THROTTLE_MS = 5000;
    const K = { sectorTrails: 'nav3-sector-trails', trailRetention: 'nav3-trail-retention' };
    const localStorage = { getItem: k => __st.has(k) ? __st.get(k) : null, setItem: (k, v) => __st.set(k, String(v)) };
    class FakeDate extends __RealDate {
      constructor(...a){ if (a.length) super(...a); else super(__clock.t); }
      static now(){ return __clock.t; }
    }
    const Date = FakeDate;
    let sectorTrailSegs = [], sectorTrailPts = [], sectorTrailShift = null, sectorOutsideSpoken = false, lastTrailSaveAt = 0;
    let sector = '강남-e';
    function currentSector(){ return sector ? {} : null; }
    function sectorTrailKey(){ return sector; }
    function saveSectorCoverage(){}
    function restoreSectorCoverage(){}
    function clearSectorCoverage(){}
    // ⚙️ 궤적 교대 시간 모달 — 입력칸·상태 글자만 흉내 낸다
    const __els = {
      'trail-retention-start-input': { value: '' }, 'trail-retention-end-input': { value: '' },
      'trail-retention-err': { textContent: '' }, 'trail-retention-state': { textContent: '' },
      'trail-retention-modal': { classList: { remove(){}, add(){} } },
    };
    function $(id){ return __els[id] || null; }
    function toast(t){ __toasts.push(t); }
    ${TRAIL_FUNCS.map(extractFunction).join('\n')}
    this.api = {
      trailShiftKST, trailEntryShift, saveSectorTrail, restoreSectorTrail, clearSectorTrail, syncTrailShift,
      get pts(){ return sectorTrailPts; },
      get segs(){ return sectorTrailSegs; },
      get shift(){ return sectorTrailShift; },
      get hours(){ return [TRAIL_RETENTION_START_HOUR, TRAIL_RETENTION_END_HOUR]; },
      get next(){ return TRAIL_RETENTION_NEXT; },
      get stateText(){ return __els['trail-retention-state'].textContent; },
      /** ⚙️ 모달에 시각을 넣고 저장을 누른다 */
      setShiftHours(start, end){
        __els['trail-retention-start-input'].value = String(start);
        __els['trail-retention-end-input'].value = String(end);
        saveTrailRetentionModal();
      },
      setSector(k){ sector = k; },
      /** 주행 한 점 — updateSectorDriving 처럼 교대를 먼저 맞추고 붙인다 */
      drive(lat, lng){
        syncTrailShift(new Date());
        sectorTrailPts.push([lat, lng]);
        let seg = sectorTrailSegs[sectorTrailSegs.length - 1];
        if (!seg){ seg = { pts: [], line: { setMap: v => __removed.push(v) }, period: 'am' }; sectorTrailSegs.push(seg); }
        seg.pts.push([lat, lng]);
      },
    };
  `;
  const ctx = { __RealDate: Date, __st: storage, __clock: clock, __removed: removed, __toasts: toasts, Math, Number, Array, String, Object, JSON };
  ctx.globalThis = ctx;
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  const store = () => JSON.parse(storage.get('nav3-sector-trails') || '{}');
  return Object.assign(ctx.api, {
    storage, removed, toasts, store,
    at(s){ clock.t = kst(s); return this; },
  });
}

/** 같은 저장소로 앱을 새로 연다 (종료·새로고침) */
const reopen = (app, opts) => makeApp(Object.assign({ storage: app.storage }, opts));

test('교대 구분 — 주간 8시 이상 20시 미만, 야간은 20시부터 다음 날 8시 전까지 전날 날짜로 한 교대', () => {
  const app = makeApp();
  const at = s => app.trailShiftKST(new Date(kst(s)));
  assert.strictEqual(at('2026-10-27T07:59'), '2026-10-26-night');
  assert.strictEqual(at('2026-10-27T08:00'), '2026-10-27-day');
  assert.strictEqual(at('2026-10-27T19:59'), '2026-10-27-day');
  assert.strictEqual(at('2026-10-27T20:00'), '2026-10-27-night');
  assert.strictEqual(at('2026-10-27T23:59'), '2026-10-27-night');
  assert.strictEqual(at('2026-10-28T00:00'), '2026-10-27-night', '자정을 넘어도 같은 야간 교대');
  assert.strictEqual(at('2026-10-28T07:59'), '2026-10-27-night');
  assert.strictEqual(at('2026-10-28T08:00'), '2026-10-28-day');
  assert.strictEqual(at('2026-11-01T03:00'), '2026-10-31-night', '달이 바뀌어도 전날 밤 교대');
});

test('⚙️ 교대 시간을 바꾸면 그 경계를 따른다 (주간 6~18시 → 야간 18~6시)', () => {
  const app = makeApp({ start: 6, end: 18 });
  const at = s => app.trailShiftKST(new Date(kst(s)));
  assert.strictEqual(at('2026-10-27T05:59'), '2026-10-26-night');
  assert.strictEqual(at('2026-10-27T06:00'), '2026-10-27-day');
  assert.strictEqual(at('2026-10-27T18:00'), '2026-10-27-night');
  const allDay = makeApp({ start: 0, end: 24 });
  assert.strictEqual(allDay.trailShiftKST(new Date(kst('2026-10-27T23:30'))), '2026-10-27-day', '0~24시면 야간 없음');
});

test('야간 궤적은 자정에 지우지 않는다 — 22시에 달리고 새벽 2시에 다시 열면 그대로', () => {
  const app = makeApp().at('2026-10-27T22:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0); app.drive(37.501, 127.0);
  app.saveSectorTrail(true);

  const later = reopen(app).at('2026-10-28T02:00');
  later.restoreSectorTrail();
  assert.strictEqual(later.pts.length, 2);
  later.drive(37.502, 127.0);
  later.saveSectorTrail(true);
  assert.strictEqual(later.store()['강남-e'].pts.length, 3, '자정 뒤 주행이 같은 야간 궤적에 이어진다');
  assert.strictEqual(later.store()['강남-e'].shift, '2026-10-27-night');

  const dawn = reopen(app).at('2026-10-28T07:59');
  dawn.restoreSectorTrail();
  assert.strictEqual(dawn.pts.length, 3);
});

test('주간 궤적은 같은 주간에만 되살린다 — 야간에 열면 빈 지도, 다른 교대 궤적이 이어지지 않는다', () => {
  const app = makeApp().at('2026-10-27T15:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0); app.drive(37.501, 127.0);
  app.saveSectorTrail(true);

  const sameDay = reopen(app).at('2026-10-27T19:30');
  sameDay.restoreSectorTrail();
  assert.strictEqual(sameDay.pts.length, 2, '같은 주간이면 되살린다');

  const night = reopen(app).at('2026-10-27T20:30');
  night.restoreSectorTrail();
  assert.strictEqual(night.pts.length, 0, '야간에는 주간 궤적을 불러오지 않는다');
  night.drive(37.6, 127.1);
  night.saveSectorTrail(true);
  const s = night.store();
  assert.deepStrictEqual(Object.keys(s), ['강남-e']);
  assert.strictEqual(s['강남-e'].shift, '2026-10-27-night');
  assert.strictEqual(s['강남-e'].pts.length, 1, '야간 궤적에는 야간 점만');

  const nextDay = reopen(app).at('2026-10-28T09:00');
  nextDay.restoreSectorTrail();
  assert.strictEqual(nextDay.pts.length, 0, '다음 날 주간은 새로 시작');
});

test('켜 둔 채 교대가 바뀌면 지난 교대 선을 지도에서 내리고 새 궤적으로 시작한다', () => {
  const app = makeApp().at('2026-10-27T19:58');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0); app.drive(37.501, 127.0);
  app.saveSectorTrail(true);
  app.at('2026-10-27T20:01');
  app.drive(37.502, 127.0);
  assert.strictEqual(app.pts.length, 1, '주간 점이 야간 궤적에 남지 않는다');
  assert.strictEqual(app.segs.length, 1);
  assert.deepStrictEqual(app.removed, [null], '주간 선은 지도에서 내렸다');
  app.saveSectorTrail(true);
  assert.strictEqual(app.store()['강남-e'].shift, '2026-10-27-night');
  assert.strictEqual(app.store()['강남-e'].pts.length, 1);
});

test('저장만 하고 주행이 없어도 교대가 바뀐 뒤 저장하면 지난 교대 궤적을 새 교대로 옮겨 적지 않는다', () => {
  const app = makeApp().at('2026-10-27T19:58');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0);
  app.saveSectorTrail(true);
  app.at('2026-10-27T20:05');
  app.saveSectorTrail(true);   // 화면 꺼짐·pagehide 등
  assert.strictEqual(app.store()['강남-e'], undefined);
});

test('교대 칸이 없는 예전 저장 기록 — 그날 주간에는 되살리고, 야간에는 불러오지 않는다', () => {
  const storage = new Map([['nav3-sector-trails', JSON.stringify({
    '강남-e': { dateKey: '2026-10-27', pts: [[37.5, 127], [37.501, 127]], segs: [{ pts: [[37.5, 127], [37.501, 127]], period: 'pm' }] },
  })]]);
  const day = makeApp({ storage }).at('2026-10-27T10:00');
  day.restoreSectorTrail();
  assert.strictEqual(day.pts.length, 2);
  assert.strictEqual(day.segs.length, 1);

  const night = makeApp({ storage: new Map(storage) }).at('2026-10-27T21:00');
  night.restoreSectorTrail();
  assert.strictEqual(night.pts.length, 0);
});

test('같은 구역을 두 번 불러와도 궤적이 겹쳐 쌓이지 않는다', () => {
  const app = makeApp().at('2026-10-27T10:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0); app.drive(37.501, 127.0);
  app.saveSectorTrail(true);
  app.restoreSectorTrail();
  app.restoreSectorTrail();
  assert.strictEqual(app.pts.length, 2);
  assert.strictEqual(app.segs.length, 1);
});

test('불러오기 전(clearSectorTrail 직후)에는 저장된 궤적을 빈 값으로 덮지 않는다', () => {
  const app = makeApp().at('2026-10-27T10:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0);
  app.saveSectorTrail(true);
  app.clearSectorTrail();
  app.saveSectorTrail(true);
  assert.strictEqual(app.store()['강남-e'].pts.length, 1);
});

test('다른 구역의 같은 교대 궤적은 남기고, 지난 교대 것만 지운다', () => {
  const app = makeApp().at('2026-10-27T21:00');
  app.restoreSectorTrail(); app.drive(37.5, 127.0); app.saveSectorTrail(true);
  app.setSector('시흥-a');
  app.restoreSectorTrail(); app.drive(37.4, 126.8); app.saveSectorTrail(true);
  assert.deepStrictEqual(Object.keys(app.store()).sort(), ['강남-e', '시흥-a']);
  app.at('2026-10-28T09:00');
  app.restoreSectorTrail(); app.drive(37.41, 126.8); app.saveSectorTrail(true);
  assert.deepStrictEqual(Object.keys(app.store()), ['시흥-a']);
  assert.strictEqual(app.store()['시흥-a'].shift, '2026-10-28-day');
});

test('⚙️ 주간 중에 교대 시간을 바꿔도 지금 궤적은 그대로 — 바꾼 시간은 지금 교대가 끝나는 20시부터', () => {
  const app = makeApp().at('2026-10-27T10:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0); app.drive(37.501, 127.0);
  app.saveSectorTrail(true);

  app.setShiftHours(6, 18);
  assert.deepStrictEqual([...app.hours], [8, 20], '지금 교대는 예전 시간 그대로');
  assert.deepStrictEqual({ ...app.next }, { start: 6, end: 18, from: kst('2026-10-27T20:00') });
  assert.match(app.toasts.pop(), /20시부터 적용/);
  assert.strictEqual(app.stateText, '주간 8~20시 → 다음 교대부터 6~18시');
  assert.deepStrictEqual(JSON.parse(app.storage.get('nav3-trail-retention')),
    { start: 8, end: 20, next: { start: 6, end: 18, from: kst('2026-10-27T20:00') } });

  app.at('2026-10-27T18:30');   // 새 시간이면 이미 야간이지만 지금 교대는 20시까지 주간
  app.drive(37.502, 127.0);
  assert.strictEqual(app.pts.length, 3, '바꾼 뒤에도 같은 궤적에 이어 붙는다');
  app.saveSectorTrail(true);
  app.restoreSectorTrail();
  assert.strictEqual(app.pts.length, 3, '다시 불러와도 그대로');
  assert.strictEqual(app.store()['강남-e'].shift, '2026-10-27-day');

  app.at('2026-10-27T20:00');
  app.drive(37.6, 127.1);
  assert.strictEqual(app.pts.length, 1, '20시에 교대가 끝나고 새 궤적');
  assert.strictEqual(app.trailShiftKST(new Date(kst('2026-10-28T06:00'))), '2026-10-28-day', '다음 날부터는 6~18시');
  assert.strictEqual(app.trailShiftKST(new Date(kst('2026-10-28T05:59'))), '2026-10-27-night');

  app.setShiftHours(6, 18);   // 20시가 지났으니 기다리던 값이 지금 시간으로 올라가 있다
  assert.deepStrictEqual([...app.hours], [6, 18]);
  assert.strictEqual(app.next, null, '같은 시간을 다시 저장하면 기다리는 값이 없다');
  assert.strictEqual(app.stateText, '주간 6~18시');
});

test('⚙️ 야간 중에 바꾸면 야간 궤적은 아침 끝날 때까지 — 새벽에 바꿔도 자정 넘긴 궤적이 남는다', () => {
  const app = makeApp().at('2026-10-27T22:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0);
  app.saveSectorTrail(true);
  app.at('2026-10-28T03:00');
  app.setShiftHours(10, 22);
  assert.strictEqual(app.next.from, kst('2026-10-28T08:00'));
  app.drive(37.501, 127.0);
  app.saveSectorTrail(true);
  app.restoreSectorTrail();
  assert.strictEqual(app.pts.length, 2);
  assert.strictEqual(app.store()['강남-e'].shift, '2026-10-27-night');
});

test('바꾼 시간으로 교대 이름이 지난 교대와 같아져도 끝난 교대의 궤적은 되살리지 않는다 (until)', () => {
  const app = makeApp().at('2026-10-27T10:00');
  app.restoreSectorTrail();
  app.drive(37.5, 127.0); app.drive(37.501, 127.0);
  app.saveSectorTrail(true);
  assert.strictEqual(app.store()['강남-e'].until, kst('2026-10-27T20:00'));
  app.setShiftHours(21, 23);   // 20시 이후 21~23시가 다시 '2026-10-27-day'
  app.at('2026-10-27T21:30');
  assert.strictEqual(app.trailShiftKST(new Date(kst('2026-10-27T21:30'))), '2026-10-27-day');
  app.restoreSectorTrail();
  assert.strictEqual(app.pts.length, 0, '아침 주간 궤적이 밤 21시 주간으로 넘어오지 않는다');
});

test('배선 —주행 측위마다 교대를 먼저 맞추고, 예전 보존 시간대 판정은 남아 있지 않다', () => {
  const drive = extractFunction('updateSectorDriving');
  assert.ok(drive.indexOf('syncTrailShift(now)') >= 0);
  assert.ok(drive.indexOf('syncTrailShift(now)') < drive.indexOf('sectorTrailPts.push'));
  assert.doesNotMatch(HTML, /inTrailRetentionWindow/);
});

/* ── 카카오톡 인앱 브라우저 ── */

function makeKakao({ inKakao = true, android = true, session = new Map(), sessionThrows = false,
                     href = 'https://example.github.io/nav-app/index.html?appKey=abc&x=1' } = {}){
  const calls = { notice: [], nav: [] };
  const els = {};
  const el = id => els[id] || (els[id] = { classList: { set: new Set(['hidden']),
    remove(c){ this.set.delete(c); }, add(c){ this.set.add(c); }, toggle(c, on){ on ? this.set.add(c) : this.set.delete(c); },
    contains(c){ return this.set.has(c); } } });
  const u = new URL(href);
  const loc = {
    href, host: u.host, pathname: u.pathname, search: u.search, protocol: u.protocol,
  };
  Object.defineProperty(loc, 'href', { get: () => href, set: v => calls.nav.push(v) });
  const src = `
    const IN_KAKAO = ${inKakao};
    const IS_ANDROID = ${android};
    const KAKAO_EXT_TRIED_KEY = 'nav3-kakao-ext-tried';
    const KAKAO_REASON = { first: 'first', download: 'download' };
    const sessionStorage = {
      getItem: k => { if (__throws) throw new Error('blocked'); return __ss.has(k) ? __ss.get(k) : null; },
      setItem: (k, v) => { if (__throws) throw new Error('blocked'); __ss.set(k, String(v)); },
    };
    const APP_MODE = false;
    function $(id){ return __el(id); }
    function showKakaoNotice(r){ __calls.notice.push(r); }
    ${['kakaoExternalUrl', 'chromeIntentUrl', 'openInExternalBrowser', 'openInChrome', 'initKakaoInApp', 'downloadBlob']
      .map(extractFunction).join('\n')}
    this.api = { kakaoExternalUrl, chromeIntentUrl, initKakaoInApp, openInChrome, downloadBlob };
  `;
  const ctx = { __ss: session, __throws: sessionThrows, __calls: calls, __el: el, location: loc, encodeURIComponent, String };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return Object.assign(ctx.api, { calls, els, session });
}

test('카카오톡 판별 — UA 의 KAKAOTALK, Android 앱(APP_MODE) 안에서는 하지 않는다', () => {
  assert.match(HTML, /const IN_KAKAO = !APP_MODE && [^;]*\/KAKAOTALK\/i\.test\(navigator\.userAgent/);
});

test('외부 브라우저 주소 — 경로·쿼리(appKey 등)를 그대로 넘긴다', () => {
  const k = makeKakao();
  const href = 'https://example.github.io/nav-app/index.html?appKey=abc&x=1';
  assert.strictEqual(k.kakaoExternalUrl(href), 'kakaotalk://web/openExternal?url=' + encodeURIComponent(href));
  k.openInChrome();
  assert.strictEqual(k.calls.nav[0],
    'intent://example.github.io/nav-app/index.html?appKey=abc&x=1#Intent;scheme=https;package=com.android.chrome;' +
    'S.browser_fallback_url=' + encodeURIComponent(href) + ';end');
});

test('카톡 안에서 처음 열면 안내 + 외부 브라우저 전환을 한 번만 시도한다 (새로고침해도 반복 안 함)', () => {
  const session = new Map();
  const k = makeKakao({ session });
  k.initKakaoInApp();
  assert.deepStrictEqual(k.calls.notice, ['first']);
  assert.strictEqual(k.calls.nav.length, 1);
  assert.match(k.calls.nav[0], /^kakaotalk:\/\/web\/openExternal\?url=/);
  assert.ok(!k.els['mi-kakao-ext'].classList.contains('hidden'), '⚙️ 메뉴에 외부 브라우저 열기');
  assert.ok(!k.els['kakao-open-chrome'].classList.contains('hidden'), '안드로이드면 크롬 버튼');

  const again = makeKakao({ session });
  again.initKakaoInApp();
  assert.deepStrictEqual(again.calls.notice, ['first'], '안내와 버튼은 다시 보여 준다');
  assert.strictEqual(again.calls.nav.length, 0, '자동 전환은 다시 시도하지 않는다');
});

test('세션 저장소를 못 쓰면 자동 전환은 하지 않고 안내만 (반복 방지)', () => {
  const k = makeKakao({ sessionThrows: true });
  k.initKakaoInApp();
  assert.deepStrictEqual(k.calls.notice, ['first']);
  assert.strictEqual(k.calls.nav.length, 0);
});

test('외부 브라우저(크롬 등)에서는 아무것도 하지 않는다 — 되돌아가는 반복이 없다', () => {
  const k = makeKakao({ inKakao: false });
  k.initKakaoInApp();
  assert.deepStrictEqual(k.calls.notice, []);
  assert.deepStrictEqual(k.calls.nav, []);
});

test('아이폰 카톡에서는 크롬 버튼을 숨긴다', () => {
  const k = makeKakao({ android: false });
  k.initKakaoInApp();
  assert.ok(k.els['kakao-open-chrome'].classList.contains('hidden'));
});

test('카톡 안에서 내려받기를 누르면 막힌 다운로드 대신 안내 창', () => {
  const k = makeKakao();
  k.downloadBlob('x', 'a.json', 'application/json');
  assert.deepStrictEqual(k.calls.notice, ['download']);
  assert.match(extractFunction('downloadTodayLog'), /^function downloadTodayLog\(options\)\{\s*if \(IN_KAKAO\)\{ showKakaoNotice\(KAKAO_REASON\.download\); return; \}/);
});

test('안내 문구 — 외부 브라우저로 열어도 카톡 안 기록은 옮겨지지 않는다고 분명히 적는다', () => {
  const modal = HTML.slice(HTML.indexOf('<div id="kakao-modal"'), HTML.indexOf('<div id="gnss-zone-modal"'));
  assert.match(modal, /카카오톡 안에 쌓인 주행기록은 옮겨지지 않습니다/);
  assert.match(modal, /브라우저마다 저장 공간이 따로/);
  assert.doesNotMatch(modal, /옮기기|이전하기|가져오기/, '기록을 옮기는 기능처럼 보이면 안 된다');
  assert.match(modal, /id="kakao-open-ext"/);
  assert.match(modal, /id="kakao-stay"/);
});
