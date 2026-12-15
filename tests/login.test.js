/*
 * 입장 화면 — 차량만 고른다 (이름은 받지 않는다)
 * 실행: node --test tests/*.test.js
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');

const HTML = fs.readFileSync(path.join(__dirname, '..', 'index.html'), 'utf8');
function extractFunction(name){
  const m = HTML.match(new RegExp('(async\\s+)?function ' + name + '\\s*\\('));
  assert.ok(m, name);
  let depth = 0;
  for (let i = HTML.indexOf('{', m.index); i < HTML.length; i++){
    if (HTML[i] === '{') depth++;
    else if (HTML[i] === '}' && --depth === 0) return HTML.slice(m.index, i + 1);
  }
}

test('입장 화면에 이름 입력이 없다', () => {
  assert.doesNotMatch(HTML, /id="login-name"/);
  assert.doesNotMatch(HTML, /이름을 입력하세요|등록되지 않은 이름/);
  assert.doesNotMatch(HTML, /ALLOWED_USERS/);
  assert.doesNotMatch(HTML, /id="badge-user"/);
  assert.match(HTML, /<div class="auth-sub">차량을 선택하세요<\/div>/);
});

test('차량만 고르면 입장 버튼이 켜지고, 세션에는 차량만 남는다', () => {
  const el = { 'login-submit': { disabled: true }, 'login-err': { textContent: 'x' } };
  const $ = id => el[id];
  const saved = {};
  const sessionStorage = { setItem: (k, v) => { saved[k] = v; } };
  let entered = 0;
  const K = { session: 'nav3-session' };
  const nowHM = () => '09:00:00';
  const enterApp = () => { entered++; };
  let vehicle = '';
  // eslint-disable-next-line no-new-func
  const api = new Function('$', 'sessionStorage', 'K', 'nowHM', 'enterApp', 'getV', 'setV',
    'let vehicle = getV();' + extractFunction('validateLogin') + extractFunction('submitLogin') +
    'return { validateLogin, submitLogin, set v(x){ vehicle = x; } };')($, sessionStorage, K, nowHM, enterApp, () => vehicle, () => {});
  api.validateLogin();
  assert.strictEqual(el['login-submit'].disabled, true, '차량을 안 고르면 꺼짐');
  api.v = '토레스 2호차';
  api.validateLogin();
  assert.strictEqual(el['login-submit'].disabled, false, '차량만 고르면 켜짐');
  api.submitLogin();
  assert.strictEqual(entered, 1);
  assert.deepStrictEqual(JSON.parse(saved['nav3-session']), { vehicle: '토레스 2호차' });
});

test('주행기록 엑셀·앱 연결에 사람 이름을 넣지 않는다', () => {
  assert.match(extractFunction('downloadTodayLog'), /const infoRow = \['차량', exportVehicle, '입장시각', loginTime\]/);
  assert.match(extractFunction('enterApp'), /appPost\('ready', \{ vehicle: vehicle, appVer: APP_VER, playing: isPlaying, voice: ttsOn \}\)/);
  assert.doesNotMatch(extractFunction('enterApp'), /\buser\b/);
});
