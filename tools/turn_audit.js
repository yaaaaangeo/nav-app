#!/usr/bin/env node
/*
 * 회전 안내 누락 점검 — routes.json 의 모든 지역·시나리오·구간을 index.html 의 실제 안내 함수로 주행 재생한다.
 *
 *   node tools/turn_audit.js                 # 지금 index.html
 *   node tools/turn_audit.js old.html        # 다른 판 (예: git show HEAD:index.html > old.html) — 고치기 전과 비교
 *   node tools/turn_audit.js --json          # 결과를 JSON 으로
 *
 * 하는 일
 *   · 고정경로가 있는 구간: 경로를 따라 1초마다(12 m/s) 측위를 넣고 updateProgress → refreshGuidance 를 돌린다.
 *     화면(턴 카드에 그 지점이 떴는가)과 음성(그 지점을 말했는가, 처음 말한 거리)을 따로 센다.
 *   · 데이터 점검: 거리 순서가 거꾸로 저장된 지점, 경로에서 떨어진 지점, 방향이 없는 문구로 표시되는 지점,
 *     안내 지점이 없는데 경로가 크게 꺾이는 곳(안내 데이터가 원래 없는 지점 후보).
 *   · 고정경로가 없는 구간(판교·시흥)은 TMAP 실시간 경로라 여기서는 검사할 수 없다 — 목록으로만 낸다.
 * 결과는 지역 / 시나리오 / 구간 ID / 위치(경로 거리 m · 좌표) / 원인 으로 나온다.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.join(__dirname, '..');

function extractFunction(html, name){
  const start = html.search(new RegExp('function ' + name + '\\s*\\('));
  if (start < 0) return null;
  let depth = 0;
  for (let i = html.indexOf('{', start); i < html.length; i++){
    if (html[i] === '{') depth++;
    else if (html[i] === '}' && --depth === 0) return html.slice(start, i + 1);
  }
  return null;
}
function extractConst(html, name){
  const m = html.match(new RegExp('const ' + name + '\\s*=\\s*([^;]+);'));
  return m ? 'const ' + name + ' = ' + m[1] + ';' : null;
}

const CONSTS = ['MATCH_BACK_M', 'MATCH_FWD_MIN_M', 'MATCH_FWD_SPEED_MS', 'MATCH_FWD_MAX_GAP_S', 'MATCH_RESTORE_M',
  'MATCH_AMBIGUITY_M', 'MATCH_HEADING_TOL_DEG', 'OFF_ROUTE_DISTANCE_M', 'GUIDE_ANNOUNCE_M', 'GUIDE_SOON_M', 'TURN_TYPE', 'NOT_A_TURN', 'DESC_HINTS',
  'STEP_ALIGN_WINDOW_M', 'STEP_ALIGN_MAX_LATERAL_M', 'GUIDE_STALE_RATIO', 'GUIDE_COVER_M', 'GUIDE_CHAIN_M'];
const FUNCS = ['haversine', 'bearing', 'bearingDiff', 'matchRoute', 'routeLateralAnywhere', 'fmtDist', 'showTurn', 'cloneLatLngList', 'cloneRouteSteps', 'normalizeFixedRoute',
  'cumulativeMeters', 'alignRouteSteps', 'routeCandidates', 'projectOnSegment', 'descAction', 'resolveTurn',
  'isActionable', 'isVoicedStep', 'buildCumulative', 'metersAt', 'nearestIndex', 'projectNearIndex', 'updateProgress',
  'refreshGuidance', 'guideAnnouncement', 'guidePhrase', 'spokenMeters'];

/** html 판의 안내 함수만 띄운 샌드박스 */
function makeSandbox(html){
  const els = {};
  const el = id => els[id] || (els[id] = {
    textContent: '',
    classList: { set: new Set(), toggle(c, on){ (on === undefined ? !this.set.has(c) : on) ? this.set.add(c) : this.set.delete(c); },
      add(c){ this.set.add(c); }, remove(c){ this.set.delete(c); }, contains(c){ return this.set.has(c); } },
  });
  const src = `
    ${CONSTS.map(n => extractConst(html, n)).filter(Boolean).join('\n')}
    let routeCoords = [], routeCum = [], routeSteps = [], curStepIdx = 0, progressM = 0, progressIdx = 0;
    let progressInit = false, announced = {}, isPlaying = true, lastMatchAt = 0;
    const spoken = [];
    function speak(t){ spoken.push({ t, m: __pos.m }); }
    function renderStepsList(){} function repaintProgress(){} function saveCheckpoint(){}
    function $(id){ return __el(id); }
    ${FUNCS.map(n => extractFunction(html, n)).filter(Boolean).join('\n')}
    this.api = {
      spoken, normalizeFixedRoute, isActionable,
      start(fixed){
        routeCoords = fixed.coords.map(p => p.slice()); buildCumulative();
        routeSteps = fixed.steps.filter(isActionable);
        curStepIdx = 0; progressM = 0; progressIdx = 0; progressInit = false; announced = {}; lastMatchAt = 0;
        spoken.length = 0;
        return routeSteps;
      },
      /** 측위 하나 — heading 은 GPS 진행 방향(없으면 null). 예전 판의 updateProgress 는 heading 을 받지 않는다 */
      step(lat, lng, heading){ updateProgress(lat, lng, heading); refreshGuidance(false); return routeSteps[curStepIdx]; },
      get cum(){ return routeCum; },
      progress(){ return progressM; },
      lastDistance(){ return nearestIndex.lastDistance; },
    };
  `;
  const ctx = { __el: el, __pos: { m: 0 }, Math, Number, Array, isFinite, String, Object, Set, console };
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  return Object.assign(ctx.api, { pos: ctx.__pos, el });
}

/* ── 기하 도구 ── */
const R = 6371000, rad = x => x * Math.PI / 180, deg = x => x * 180 / Math.PI;
function hv(a, b){
  const dLat = rad(b[0] - a[0]), dLng = rad(b[1] - a[1]);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a[0])) * Math.cos(rad(b[0])) * Math.sin(dLng / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}
function brg(a, b){
  const y = Math.sin(rad(b[1] - a[1])) * Math.cos(rad(b[0]));
  const x = Math.cos(rad(a[0])) * Math.sin(rad(b[0])) - Math.sin(rad(a[0])) * Math.cos(rad(b[0])) * Math.cos(rad(b[1] - a[1]));
  return (deg(Math.atan2(y, x)) + 360) % 360;
}
function cumOf(coords){ const c = [0]; for (let i = 1; i < coords.length; i++) c.push(c[i - 1] + hv(coords[i - 1], coords[i])); return c; }
function pointAt(coords, cum, m){
  if (m <= 0) return coords[0].slice();
  for (let i = 1; i < coords.length; i++){
    if (cum[i] >= m){
      const t = (m - cum[i - 1]) / ((cum[i] - cum[i - 1]) || 1);
      return [coords[i - 1][0] + (coords[i][0] - coords[i - 1][0]) * t, coords[i - 1][1] + (coords[i][1] - coords[i - 1][1]) * t];
    }
  }
  return coords[coords.length - 1].slice();
}
/** m 지점 앞뒤 arm 미터의 진행 방향 차이 (+오른쪽) */
function bendAt(coords, cum, m, arm){
  const total = cum[cum.length - 1];
  if (m - arm < 0 || m + arm > total) return null;
  const a = pointAt(coords, cum, m - arm), b = pointAt(coords, cum, m), c = pointAt(coords, cum, m + arm);
  if (hv(a, b) < arm * 0.5 || hv(b, c) < arm * 0.5) return null;
  return ((brg(b, c) - brg(a, b) + 540) % 360) - 180;
}
/** 점에서 경로까지 최소 거리 (꼭짓점·선분 평면 근사) */
function lateralToRoute(coords, p){
  let best = Infinity;
  const kx = 111320 * Math.cos(rad(p[0])), ky = 110540;
  for (let i = 0; i < coords.length - 1; i++){
    const a = coords[i], b = coords[i + 1];
    const bx = (b[1] - a[1]) * kx, by = (b[0] - a[0]) * ky, px = (p[1] - a[1]) * kx, py = (p[0] - a[0]) * ky;
    const L = bx * bx + by * by, t = L ? Math.max(0, Math.min(1, (px * bx + py * by) / L)) : 0;
    best = Math.min(best, Math.hypot(px - bx * t, py - by * t));
  }
  return best;
}

/* 결정적인 흔들림 (같은 입력이면 같은 결과) */
function rng(seed){ let s = seed >>> 0; return () => ((s = (s * 1664525 + 1013904223) >>> 0) / 4294967296); }

const SPEED_MS = 12, JITTER_M = 2;
const BEND_DEG = 60, BEND_ARM_M = 25, BEND_STEP_NEAR_M = 40;
const NO_DIRECTION = new Set(['계속 진행', '안내 지점', '진입', '진출']);

function phraseOf(step){ return step.turnType === 201 ? '목적지' : ((step.road ? step.road + ' 방면 ' : '') + step.label); }

/** 한 구간을 주행 재생하고 문제 목록을 낸다 */
function auditLeg(sb, rawFixed, where){
  const issues = [];
  const add = (kind, m, p, detail) => issues.push(Object.assign({ kind, atM: Math.round(m), lat: p ? +p[0].toFixed(6) : null, lng: p ? +p[1].toFixed(6) : null, detail }, where));

  // 데이터 점검 — 저장된 그대로
  const rawSteps = Array.isArray(rawFixed.steps) ? rawFixed.steps : [];
  let prevAt = -1;
  rawSteps.forEach((s, i) => {
    if (s.atMeters + 1 < prevAt) add('DATA_ORDER', s.atMeters, [s.lat, s.lng],
      `${i}번 ${s.turnType} "${s.label}" 의 거리(${Math.round(s.atMeters)}m)가 앞 지점(${Math.round(prevAt)}m)보다 작게 저장됨 — 같은 곳을 두 번 지나는 경로`);
    prevAt = Math.max(prevAt, s.atMeters);
    const lat = lateralToRoute(rawFixed.coords, [s.lat, s.lng]);
    if (lat > 20) add('DATA_OFF_ROUTE', s.atMeters, [s.lat, s.lng], `${i}번 안내 지점이 경로에서 ${lat.toFixed(0)}m 떨어짐`);
  });

  const fixed = sb.normalizeFixedRoute(rawFixed);
  const steps = sb.start(fixed);
  const coords = fixed.coords, cum = cumOf(coords), total = cum[cum.length - 1];

  // 화면에 방향 없이 보이는 지점
  steps.forEach(s => {
    if (s.turnType !== 201 && NO_DIRECTION.has(s.label)) add('SCREEN_NO_DIRECTION', s.atMeters, [s.lat, s.lng],
      `turnType ${s.turnType} 이 "${s.label}" 로 표시됨 (desc: ${String(s.desc).slice(0, 40)})`);
  });

  // 안내 데이터가 없는 꺾임 (보조 정보 후보 — 안내를 지어내지 않는다)
  for (let m = BEND_ARM_M; m <= total - BEND_ARM_M; m += 10){
    const b = bendAt(coords, cum, m, BEND_ARM_M);
    if (b == null || Math.abs(b) < BEND_DEG) continue;
    const near = rawSteps.some(s => Math.abs(s.atMeters - m) <= BEND_STEP_NEAR_M) ||
                 steps.some(s => Math.abs(s.atMeters - m) <= BEND_STEP_NEAR_M);
    if (!near){ add('NO_GUIDANCE_DATA_BEND', m, pointAt(coords, cum, m), `경로가 ${b > 0 ? '오른쪽' : '왼쪽'}으로 ${Math.abs(b).toFixed(0)}° 꺾이는데 TMAP 안내 지점이 없음`); m += 40; }
  }

  // 주행 재생
  const rnd = rng(where.legId.split('').reduce((a, c) => a * 31 + c.charCodeAt(0), 7));
  const shown = new Set();
  for (let m = 0; m <= total + SPEED_MS; m += SPEED_MS){
    const mm = Math.min(m, total);
    sb.pos.m = mm;
    const p = pointAt(coords, cum, mm);
    const j = [(rnd() * 2 - 1) * JITTER_M / 111320, (rnd() * 2 - 1) * JITTER_M / 88000];
    const ahead = pointAt(coords, cum, Math.min(total, mm + 8)), behind = pointAt(coords, cum, Math.max(0, mm - 8));
    const course = hv(behind, ahead) > 3 ? brg(behind, ahead) : null;   // GPS 진행 방향 흉내 (경로 방향)
    const cur = sb.step(p[0] + j[0], p[1] + j[1], course);
    if (cur){
      const ci = steps.indexOf(cur);
      shown.add(ci);
      // 바로 뒤 회전이 카드의 "이어서 ▸" 줄로 함께 보이는 경우 (지금 판에만 있다)
      const then = sb.el('turn-then');
      if (then.classList.contains('on') && then.textContent) shown.add(ci + 1);
    }
  }
  // 음성 → 안내 지점: 말한 문구에 그 지점의 문구가 들어 있고, 그때 아직 지나지 않은(-15m) 520m 안의 지점 중 가장 가까운 것
  const firstSaid = new Map();
  for (const sp of Array.from(sb.spoken)){
    const cands = steps.map((s, i) => ({ s, i })).filter(({ s }) =>
      s.atMeters >= sp.m - 15 && s.atMeters - sp.m <= 520 && sp.t.includes(phraseOf(s)));
    for (const { s, i } of cands.sort((a, b) => a.s.atMeters - b.s.atMeters)){
      if (!firstSaid.has(i)) firstSaid.set(i, s.atMeters - sp.m);
      if (!sp.t.includes('이어서')) break;
    }
  }
  steps.forEach((s, i) => {
    const p = [s.lat, s.lng];
    if (!shown.has(i)){
      const prev = steps[i - 1];
      if (s.turnType === 201 && prev && s.atMeters - prev.atMeters < 15 + SPEED_MS + 5)   // 지난 회전 판정(15m) + 측위 1회 간격 안
        add('INFO_DEST_AT_LAST_TURN', s.atMeters, p, `목적지가 마지막 안내 "${prev.label}" 와 ${Math.round(s.atMeters - prev.atMeters)}m — 카드에는 마지막 회전이 도착까지 남는다`);
      else add('SCREEN_MISSING', s.atMeters, p, `"${s.label}" 이 턴 카드에 한 번도 뜨지 않음`);
    }
    const voiced = s.voiced !== false;
    if (!voiced) return;
    if (!firstSaid.has(i)) { add('VOICE_MISSING', s.atMeters, p, `"${phraseOf(s)}" 을 한 번도 말하지 않음`); return; }
    const approach = s.atMeters - (i > 0 ? steps[i - 1].atMeters : 0);
    const first = firstSaid.get(i);
    if (approach >= 230 && first < 150) add('VOICE_LATE', s.atMeters, p,
      `앞 지점과 ${Math.round(approach)}m 떨어져 있는데 처음 말한 것이 ${Math.round(first)}m 앞 (200m 단계 누락)`);
  });
  return { issues, steps: steps.length, voiced: steps.filter(s => s.voiced !== false).length };
}

function audit(html, routes){
  const sb = makeSandbox(html);
  const report = { legs: 0, steps: 0, voiced: 0, issues: [], noFixed: [] };
  const fixedRoutes = routes.fixedRoutes || {};
  for (const [key, legs] of Object.entries(routes.customLegs || {})){
    const [region, sc] = [key.slice(0, key.lastIndexOf('-')), key.slice(key.lastIndexOf('-') + 1)];
    const scName = (routes.scMeta && routes.scMeta[key] && routes.scMeta[key].name) || sc;
    (legs || []).forEach((leg, i) => {
      const where = { region, scenario: key + ' ' + scName, legNo: i + 1, legId: leg.id };
      const f = fixedRoutes[leg.id];
      if (!f){ report.noFixed.push(where); return; }
      const r = auditLeg(sb, f, where);
      report.legs++; report.steps += r.steps; report.voiced += r.voiced;
      report.issues.push(...r.issues);
    });
  }
  return report;
}

const KIND_LABEL = {
  DATA_ORDER: '데이터 — 거리 순서가 거꾸로 저장됨',
  DATA_OFF_ROUTE: '데이터 — 안내 지점이 경로에서 떨어짐',
  SCREEN_NO_DIRECTION: '화면 — 방향 없는 문구로 표시',
  SCREEN_MISSING: '화면 — 턴 카드에 뜨지 않음',
  VOICE_MISSING: '음성 — 말하지 않음',
  VOICE_LATE: '음성 — 200m 전 안내 누락 (늦게 처음 말함)',
  NO_GUIDANCE_DATA_BEND: '데이터 없음 — 경로가 꺾이는데 TMAP 안내 지점이 없음 (안내를 지어내지 않음)',
  INFO_DEST_AT_LAST_TURN: '참고 — 목적지가 마지막 회전 바로 뒤 (누락 아님)',
};

function printReport(r, title){
  console.log('\n══ ' + title + ' ══');
  console.log(`고정경로 구간 ${r.legs}개 · 안내 지점 ${r.steps}개 (음성 ${r.voiced}개)`);
  const by = {};
  r.issues.forEach(x => (by[x.kind] = by[x.kind] || []).push(x));
  Object.keys(KIND_LABEL).forEach(k => {
    const list = by[k] || [];
    console.log(`\n[${k}] ${KIND_LABEL[k]} — ${list.length}건`);
    list.forEach(x => console.log(`  ${x.region} | ${x.scenario} | ${x.legNo}번 ${x.legId} | ${x.atM}m (${x.lat}, ${x.lng}) | ${x.detail}`));
  });
  console.log(`\n[NO_FIXED_ROUTE] 고정경로 없음 — TMAP 실시간 경로라 오프라인 검사 불가: ${r.noFixed.length}개 구간`);
  const g = {};
  r.noFixed.forEach(w => (g[w.scenario] = g[w.scenario] || []).push(w.legNo + '번 ' + w.legId));
  Object.entries(g).forEach(([sc, l]) => console.log(`  ${sc}: ${l.join(', ')}`));
}

module.exports = { audit, makeSandbox, auditLeg };

if (require.main === module){
  const args = process.argv.slice(2);
  const json = args.includes('--json');
  const file = args.find(a => !a.startsWith('--')) || path.join(ROOT, 'index.html');
  const html = fs.readFileSync(file, 'utf8');
  const routes = JSON.parse(fs.readFileSync(path.join(ROOT, 'routes.json'), 'utf8'));
  const r = audit(html, routes);
  if (json) console.log(JSON.stringify(r, null, 2));
  else printReport(r, path.basename(file));
}
