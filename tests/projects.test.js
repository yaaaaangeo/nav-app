/*
 * 과제 — 차량마다 시나리오 묶음이 다르다
 *   토레스 1~4호차: 기존 시나리오 / 토레스 5호차: 따로 / 아이오닉: 따로 (둘 다 아직 빈 과제)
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
function extractBlock(startText){
  const start = HTML.indexOf(startText);
  assert.ok(start >= 0, startText);
  let depth = 0;
  for (let i = HTML.indexOf('{', start); i < HTML.length; i++){
    if (HTML[i] === '{') depth++;
    else if (HTML[i] === '}' && --depth === 0) return HTML.slice(start, HTML.indexOf(';', i) + 1);
  }
  throw new Error(startText);
}
const VEHICLES_SRC = HTML.match(/const VEHICLES = \[[\s\S]*?\];/)[0];

function load(){
  const ctx = { SCENARIOS: { 강남: { a: { name: 'ㄹ자 그리드', legs: [{ id: 'L1' }] } }, 판교: { a: { legs: [] } } } };
  vm.createContext(ctx);
  vm.runInContext(`
    ${VEHICLES_SRC}
    const PROJECT_EMPTY_REGION = '미정';
    ${extractFunction('emptyProjectScenarios')}
    ${extractBlock('const PROJECTS = {')}
    ${extractFunction('vehicleProject')}
    ${extractFunction('activateProject')}
    this.out = { VEHICLES, PROJECTS, vehicleProject, activateProject };
  `, ctx);
  return Object.assign(ctx.out, { ctx });
}

test('차량별 과제 — 토레스 1~4 / 토레스 5 / 아이오닉', () => {
  const { vehicleProject, VEHICLES } = load();
  ['토레스 1호차', '토레스 2호차', '토레스 3호차', '토레스 4호차'].forEach(v => assert.strictEqual(vehicleProject(v), 'torres', v));
  assert.strictEqual(vehicleProject('토레스 5호차'), 'torres5');
  assert.strictEqual(vehicleProject('토레스5호차'), 'torres5');
  ['아이오닉 1호차', '아이오닉 2호차', '아이오닉 3호차', '아이오닉 4호차'].forEach(v => assert.strictEqual(vehicleProject(v), 'ioniq', v));
  assert.strictEqual(vehicleProject('1호차'), 'torres');   // 옛 표기(차종 없음)는 토레스
  VEHICLES.forEach(v => assert.ok(vehicleProject(v)));
});

test('토레스 1~4호차는 기존 시나리오를 그대로 쓴다', () => {
  const { activateProject, ctx } = load();
  activateProject('토레스 2호차');
  assert.strictEqual(Object.keys(ctx.SCENARIOS).join(), '강남,판교');
  assert.strictEqual(ctx.SCENARIOS.강남.a.legs.length, 1);
});

test('토레스 5호차·아이오닉은 기존 시나리오가 보이지 않는 빈 과제', () => {
  for (const v of ['토레스 5호차', '아이오닉 3호차']){
    const { activateProject, ctx } = load();
    const p = activateProject(v);
    assert.ok(p.name);
    assert.strictEqual(Object.keys(ctx.SCENARIOS).join(), '미정', v);
    assert.strictEqual(ctx.SCENARIOS.미정.a.legs.length, 0);
    assert.ok(Array.isArray(ctx.SCENARIOS.미정.center));
  }
});

test('세 과제의 이름이 서로 다르다', () => {
  const { PROJECTS } = load();
  const names = Object.values(PROJECTS).map(p => p.name);
  assert.strictEqual(new Set(names).size, 3);
});
