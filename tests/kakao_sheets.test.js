/*
 * 카카오 안내 기록 — 주행기록 엑셀의 다른 시트로 들어간다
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
  throw new Error(name);
}

function load(navApp){
  const appended = [];
  const ctx = {
    NAV_APP: navApp, console: { warn(){} },
    XLSX: { utils: {
      aoa_to_sheet: rows => ({ rows }),
      book_append_sheet: (wb, ws, name) => { appended.push({ name, ws }); },
    } },
  };
  vm.createContext(ctx);
  ctx.setTimeout = setTimeout; ctx.clearTimeout = clearTimeout;
  vm.runInContext('const KAKAO_SHEETS_TIMEOUT_MS = 50; let kakaoSheetsWaiter = null;' +
    extractFunction('kakaoTripSheets') + extractFunction('parseKakaoSheets') + extractFunction('appendKakaoSheets') +
    'this.out = { kakaoTripSheets, appendKakaoSheets, ready(){ const w = kakaoSheetsWaiter; kakaoSheetsWaiter = null; if (w) w(); } };', ctx);
  return Object.assign(ctx.out, { appended });
}

const SAMPLE = {
  sessions: [{ id: 'abc', bytes: 10 }],
  sheets: [
    { name: '카카오_안내', cols: [20, 10], rows: [['시각', '세션'], ['2026-12-18 12:00:00', 'abc']] },
    { name: '카카오_안전운행', cols: [20], rows: [['시각']] },   // 머리글뿐 — 넣지 않는다
  ],
};

/** 앱 흉내 — Start 하면 따로 만들고 다 되면 onKakaoTripSheets 로 알린다 */
function fakeApp(text){
  let m;
  const app = { kakaoTripSheetsStart(){ setTimeout(() => m.ready(), 5); return true; }, kakaoTripSheetsTake: () => text };
  m = load(app);
  return m;
}

test('앱이 준 카카오 기록 시트를 내용 있는 것만 덧붙인다 (앱이 따로 만들고 다 되면 받는다)', async () => {
  const m = fakeApp(JSON.stringify(SAMPLE));
  const k = await m.kakaoTripSheets();
  assert.strictEqual(k.sessions[0].id, 'abc');
  m.appendKakaoSheets({}, k);
  assert.deepStrictEqual(m.appended.map(a => a.name), ['카카오_안내']);
  assert.strictEqual(m.appended[0].ws['!cols'][0].wch, 20);
});

test('기록이 없거나 옛 앱·브라우저면 시트를 넣지 않는다', async () => {
  assert.strictEqual(await load(null).kakaoTripSheets(), null);
  assert.strictEqual(await load({}).kakaoTripSheets(), null);
  assert.strictEqual(await fakeApp('').kakaoTripSheets(), null);
  assert.strictEqual(await fakeApp('{broken').kakaoTripSheets(), null);
  const onlyHeaders = { sessions: [], sheets: [{ name: 'x', rows: [['a']] }] };
  assert.strictEqual(await fakeApp(JSON.stringify(onlyHeaders)).kakaoTripSheets(), null);
  // 앱이 끝내 알려 주지 않으면 기다리다 카카오 시트 없이 진행한다
  assert.strictEqual(await load({ kakaoTripSheetsStart(){ return true; }, kakaoTripSheetsTake: () => '' }).kakaoTripSheets(), null);
});

test('엑셀 저장 요청에 넣은 카카오 세션을 함께 보낸다 (저장 뒤 앱이 보관 처리)', () => {
  const src = extractFunction('downloadTodayLog');
  assert.match(src, /await kakaoTripSheets\(\)/);
  assert.match(src, /appendKakaoSheets\(wb, kakao\)/);
  assert.match(src, /kakaoSessions: kakao \? kakao\.sessions : \[\]/);
  assert.match(src, /!rows0\.length && !kakao/);
});
