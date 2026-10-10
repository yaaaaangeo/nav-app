/*
 * Android 앱 연결 모드 — 웹앱이 '수집경로 Auto' 앱 안(WebView)에서 열렸을 때
 * 실행: node --test tests/*.test.js
 *
 * index.html 의 실제 함수를 잘라 와서 window.NavApp 이 있는 상태(APP_MODE = true)로 돌린다.
 * 브라우저에서의 동작(APP_MODE = false)은 나머지 테스트들이 그대로 확인한다.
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

const FUNCS = ['speak', 'speakInfo', 'appPost', 'appPostSelection', 'appSave', 'textToBase64', 'startGps', 'requestWakeLock'];

function makeApp({ appMode = true } = {}){
  const app = { posts: [], webSpoken: [], watched: 0 };
  const src = `
    const APP_MODE = ${appMode};
    const NAV_APP = APP_MODE ? { post(type, json){ __app.posts.push([type, JSON.parse(json)]); } } : null;
    let appEchoOff = false;
    let ttsOn = true, loc = '강남', scKey = 'b', legIdx = 1, watchId = null, wakeLock = null;
    let legs = [{ id: 'GN-M-BASE-01' }, { id: 'GN-M-BASE-02' }];
    function currentSector(){ return null; }
    function setGpsBadge(){}
    function onGps(){} function onGpsError(){}
    function renderWakeLockState(){}
    const navigator = { geolocation: { watchPosition(){ __app.watched++; return 1; } } };
    const window = { speechSynthesis: { cancel(){}, speak(u){ __app.webSpoken.push(u.text); } } };
    function SpeechSynthesisUtterance(t){ this.text = t; }
    ${FUNCS.map(extractFunction).join('\n')}
    __app.api = { speak, speakInfo, appPostSelection, startGps, requestWakeLock, textToBase64,
      setEcho(v){ appEchoOff = v; }, setTts(v){ ttsOn = v; } };
  `;
  vm.runInNewContext(src, { __app: app, JSON, TextEncoder, btoa: s => Buffer.from(s, 'binary').toString('base64'), String, console });
  return app;
}

test('앱 안: 길 안내 음성은 웹이 말하지 않는다 (Android 가 말한다 — 이중 음성 방지)', () => {
  const app = makeApp();
  app.api.speak('200미터 앞 우회전', true);
  assert.deepStrictEqual(app.webSpoken, []);
  assert.strictEqual(app.posts.length, 0);
});

test('앱 안: GNSS·구역 알림 음성은 Android 음성으로 보낸다, 🔊 꺼짐이면 보내지 않는다', () => {
  const app = makeApp();
  app.api.speakInfo('전방 터널 예상 구간입니다.');
  assert.deepStrictEqual(JSON.parse(JSON.stringify(app.posts)), [['speak', { text: '전방 터널 예상 구간입니다.' }]]);
  app.api.setTts(false);
  app.api.speakInfo('구역을 벗어났습니다');
  assert.strictEqual(app.posts.length, 1);
  assert.deepStrictEqual(app.webSpoken, []);
});

test('브라우저: 알림 음성은 지금처럼 웹이 직접 말한다', () => {
  const app = makeApp({ appMode: false });
  app.api.speakInfo('구역을 벗어났습니다');
  assert.deepStrictEqual(app.webSpoken, ['구역을 벗어났습니다']);
  assert.strictEqual(app.posts.length, 0);
});

test('앱 안: 웹이 GPS 를 따로 켜지 않는다 (Android 가 넘겨준다), 화면 꺼짐 방지는 앱이 맡는다', async () => {
  const app = makeApp();
  app.api.startGps();
  assert.strictEqual(app.watched, 0);
  assert.strictEqual(await app.api.requestWakeLock(), true);
  const web = makeApp({ appMode: false });
  web.api.startGps();
  assert.strictEqual(web.watched, 1, '브라우저에서는 지금처럼 GPS 를 켠다');
});

test('앱 안: 구간 선택을 앱에 알리고, 앱이 바꾼 것을 반영하는 중에는 다시 보내지 않는다', () => {
  const app = makeApp();
  app.api.appPostSelection();
  assert.deepStrictEqual(JSON.parse(JSON.stringify(app.posts)), [['select',
    { key: '강남-b', loc: '강남', sc: 'b', legIndex: 1, legId: 'GN-M-BASE-02', sector: false }]]);
  app.api.setEcho(true);
  app.api.appPostSelection();
  assert.strictEqual(app.posts.length, 1);
});

test('파일 저장용 base64 — 한글 CSV 가 깨지지 않는다', () => {
  const app = makeApp();
  const b64 = app.api.textToBase64('﻿번호,날짜\r\n1,2026-10-09');
  assert.strictEqual(Buffer.from(b64, 'base64').toString('utf8'), '﻿번호,날짜\r\n1,2026-10-09');
});
