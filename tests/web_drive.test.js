const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const { webcrypto } = require('node:crypto');

function fixture() {
  const records = new Map(), requests = [], notices = [];
  let tokenCallback, pickerCallback, failUpload = false, existing = false, folderName = '2. 주행 기록', parentName = null, pickerCount = 0;
  const local = new Map();
  const db = { close() {}, createObjectStore() {}, transaction() {
    const tx = { objectStore() { return {
      put(value) { return act(() => records.set(value.id, value)); },
      getAll() { return act(() => Array.from(records.values())); },
      delete(id) { return act(() => records.delete(id)); }
    }; } };
    function act(fn) { const req = {}; setImmediate(() => { req.result = fn(); req.onsuccess?.(); tx.oncomplete?.(); }); return req; }
    return tx;
  } };
  const indexedDB = { open() { const req = {}; setImmediate(() => { req.result = db; req.onupgradeneeded?.(); req.onsuccess?.(); }); return req; } };
  class DocsView { setIncludeFolders(){ return this; } setSelectFolderEnabled(){ return this; } setMode(){ return this; } }
  class PickerBuilder { addView(){return this;} setOAuthToken(){return this;} setDeveloperKey(){return this;} setAppId(){return this;}
    setTitle(){return this;} setCallback(cb){pickerCallback=cb; return this;} build(){return {setVisible(){pickerCount++;}};} }
  const google = { accounts: { oauth2: { initTokenClient(opts) { tokenCallback=opts.callback; return {requestAccessToken(){}}; } } },
    picker: { DocsView, PickerBuilder, ViewId: {FOLDERS: 1}, DocsViewMode: {LIST: 1}, Action: {PICKED: 'picked'} } };
  const window = { google, gapi: { load(name, opts) { opts.callback(); } }, webDriveNotice: msg => notices.push(msg),
    localStorage: { getItem:k=>local.get(k) || null, setItem:(k,v)=>local.set(k,v) } };
  const fetch = async (url, options) => { requests.push({url, options});
    if (url.includes('/upload/')) return {ok: !failUpload, status: 503, json: async () => ({id:'uploaded'})};
    if (url.includes('/drive/v3/files/folder?')) return {ok:true, json:async()=>({id:'folder', name:folderName, parents:['parent'],
      mimeType:'application/vnd.google-apps.folder', capabilities:{canAddChildren:true}})};
    if (url.includes('/drive/v3/files/parent?')) return parentName ? {ok:true, json:async()=>({name:parentName})} : {ok:false, status:404, json:async()=>({})};
    return {ok:true, json: async () => ({files: existing ? [{id:'already'}] : []})}; };
  vm.runInNewContext(fs.readFileSync(require.resolve('../web-drive.js'), 'utf8'),
    { window, google, gapi: window.gapi, indexedDB, fetch, crypto: webcrypto, Blob, console, setTimeout });
  return { drive: window.WebDrive, records, requests, notices,
    fail(value) { failUpload=value; }, existing(value) { existing=value; }, folderName(value) { folderName=value; }, parentName(value) { parentName=value; },
    pickerCount(){ return pickerCount; },
    connect(vehicle='토레스 1호차') { const before=pickerCount; window.WebDrive.connect(vehicle); tokenCallback({access_token:'test', expires_in:3600});
      if (pickerCount > before) pickerCallback({action:'picked', docs:[{id:'folder'}]}); } };
}
const tick = () => new Promise(r => setTimeout(r, 120));   // 폴더 확인(부모 폴더까지 읽기)·전송이 끝날 때까지

test('대기 파일이 없으면 전송 완료 대신 파일이 없다고 알린다', async () => {
  const f=fixture(); f.connect(); await tick();
  assert.equal(f.requests.filter(r => r.url.includes('/upload/')).length, 0);
  assert.match(f.notices.at(-1), /전송 대기 중인 파일은 없습니다/);
});

test('오프라인 전송은 대기열에 보존하고 연결하면 선택한 폴더에 보낸다', async () => {
  const f=fixture();
  await f.drive.enqueue('result-1','result.json','application/json',new Blob(['{}']),'토레스 1호차');
  assert.equal(f.records.size,1); assert.equal(f.requests.length,0);
  f.connect(); await tick();
  assert.equal(f.records.size,0);
  const upload=f.requests.find(r => r.url.includes('/upload/'));
  assert.ok(upload);
  assert.match(await upload.options.body.text(), /"parents":\["folder"\]/);
});

test('전송 실패 시 남겨두고 같은 파일이 이미 있으면 중복 생성하지 않는다', async () => {
  const f=fixture(); f.fail(true);
  await f.drive.enqueue('result-2','result.json','application/json',new Blob(['{}']),'토레스 1호차');
  f.connect(); await tick(); assert.equal(f.records.size,1);
  const state = await f.drive.status('토레스 1호차');
  assert.equal(state.queued, 1); assert.equal(state.connected, true);
  assert.match(state.lastResult, /Drive HTTP 503/);
  f.existing(true); f.fail(false); await f.drive.flush();
  assert.equal(f.records.size,0);
  assert.equal(f.requests.filter(r => r.url.includes('/upload/')).length,1);
});

test('차량 폴더는 기억하고 다른 호차 기록은 그 폴더로 보내지 않는다', async () => {
  const f=fixture();
  await f.drive.enqueue('one','one.json','application/json',new Blob(['1']),'토레스 1호차');
  await f.drive.enqueue('two','two.json','application/json',new Blob(['2']),'토레스 2호차');
  f.connect(); await tick();
  assert.equal(f.records.size,1); assert.ok(f.records.has('two'));
  assert.equal(f.pickerCount(),1);
  f.connect(); await tick();
  assert.equal(f.pickerCount(),1); assert.ok(f.records.has('two'));
});

test('차량 폴더 안의 2. 주행 기록 폴더만 받는다 — 차량 폴더나 다른 폴더는 거절', async () => {
  for (const name of ['1호차', '3. SSD 용량 사진']) {
    const f=fixture(); f.folderName(name);
    await f.drive.enqueue('one','one.json','application/json',new Blob(['1']),'토레스 1호차');
    f.connect(); await tick();
    assert.equal(f.records.size,1);
    assert.equal(f.requests.filter(r => r.url.includes('/upload/')).length,0);
    assert.ok(f.notices.some(x => x.includes("Torres/1호차 안의 '2. 주행 기록' 폴더")), name);
  }
  const g=fixture(); g.folderName('2.주행기록'); g.parentName('1호차');   // 띄어쓰기는 달라도 된다
  await g.drive.enqueue('one','one.json','application/json',new Blob(['1']),'토레스 1호차');
  g.connect(); await tick();
  assert.equal(g.records.size,0);
});

test('다른 차량의 2. 주행 기록 폴더에는 보내지 않는다', async () => {
  const f=fixture(); f.parentName('2호차');
  await f.drive.enqueue('one','one.json','application/json',new Blob(['1']),'토레스 1호차');
  f.connect(); await tick();
  assert.equal(f.records.size,1);
  assert.ok(f.notices.some(x => x.includes('2호차 폴더가 아니라')));
});

test('아이오닉 1호차는 아이오닉 기록만 보내고, 같은 번호 토레스 기록은 남긴다', async () => {
  const f=fixture(); f.parentName('1호차');
  await f.drive.enqueue('torres','t.xlsx','application/octet-stream',new Blob(['t']),'토레스 1호차');
  await f.drive.enqueue('ioniq','i.xlsx','application/octet-stream',new Blob(['i']),'아이오닉 1호차');
  f.connect('아이오닉 1호차'); await tick();
  assert.ok(f.records.has('torres')); assert.ok(!f.records.has('ioniq'));
  const h=fixture(); h.parentName('아이오닉1호차');   // 예전 이름의 차량 폴더 안이어도 받는다
  await h.drive.enqueue('ioniq','i.xlsx','application/octet-stream',new Blob(['i']),'아이오닉 1호차');
  h.connect('아이오닉 1호차'); await tick();
  assert.ok(!h.records.has('ioniq'));
});

test('예전 키(1호차)로 대기 중이던 기록은 토레스 1호차 폴더로 보낸다', async () => {
  const f=fixture();
  f.records.set('old',{id:'old',name:'old.xlsx',vehicle:'1호차',mime:'application/octet-stream',data:new Blob(['o'])});
  f.connect('토레스 1호차'); await tick();
  assert.equal(f.records.size,0);
  assert.equal(f.requests.filter(r=>r.url.includes('/upload/')).length,1);
});

test('차량 정보 없는 이전 대기 파일은 어느 호차로도 자동 전송하지 않는다', async () => {
  const f=fixture();
  f.records.set('old',{id:'old',name:'old.json',mime:'application/json',data:new Blob(['{}'])});
  f.connect(); await tick();
  const status=await f.drive.status('1호차');
  assert.equal(status.unassigned,1); assert.equal(f.records.size,1);
  assert.equal(f.requests.filter(r=>r.url.includes('/upload/')).length,0);
});

test('이전에 대기한 CSV는 전송하지 않고 보존한다', async () => {
  const f=fixture();
  f.records.set('old-csv',{id:'old-csv',name:'old.csv',vehicle:'1호차',mime:'text/csv',data:new Blob(['test'])});
  f.connect(); await tick();
  const status=await f.drive.status('1호차');
  assert.equal(status.blockedCsv,1); assert.equal(f.records.size,1);
  assert.equal(f.requests.filter(r=>r.url.includes('/upload/')).length,0);
  await assert.rejects(f.drive.enqueue('new-csv','new.csv','text/csv',new Blob(['x']),'1호차'), /엑셀/);
});

test('자정을 넘긴 주행 기록은 양쪽 날짜를 보존하고 GPS 파일을 대기열에 넣는다', async () => {
  const html=fs.readFileSync(require.resolve('../index.html'),'utf8');
  const start=html.indexOf('async function downloadTodayLog(options)');
  const end=html.indexOf('\nfunction downloadBlob(', start);
  assert.ok(start >= 0 && end > start);
  const stored=[], sheet=[];
  const rows={ '2026-12-13': [{date:'2026-12-13',time:'23:59:59',pos:'a'}],
    '2026-12-14': [{date:'2026-12-14',time:'00:00:01',pos:'b'}] };
  const context={ APP_MODE:false, IN_KAKAO:false, todayKey:()=> '2026-12-14',
    getTripEntriesByDate: async d => rows[d] || [], sessionStorage:{getItem:()=>''}, vehicle:'1',
    GNSS_LOG_HEADERS:[], TRAFFIC_PLACEHOLDER:'', gnssLogCols:()=>[],
    XLSX:{utils:{aoa_to_sheet: aoa => {sheet.push(...aoa); return {};},book_new:()=>({}),book_append_sheet:()=>{}},
      write:()=>new Uint8Array([1,2,3]), writeFile:()=>{throw Error('unexpected download');}},
    tripLogFileName:()=> 'test.xlsx', WebDrive:{enqueue: async (...args)=> stored.push(args)},
    Blob, console, String, Promise, Date, setTimeout };
  vm.runInNewContext(html.slice(start,end)+'\nthis.run=downloadTodayLog;',context);
  await context.run({webQueueId:'session',driveDate:'2026-12-13'});
  assert.equal(stored.length,1); assert.equal(stored[0][0],'session-gps');
  assert.deepEqual(sheet.slice(3).map(row=>row[1]), ['2026-12-13','2026-12-14']);
});

test('엑셀을 불러오지 못하면 CSV로 바꾸지 않고 오류를 알린다', async () => {
  const html=fs.readFileSync(require.resolve('../index.html'),'utf8');
  const start=html.indexOf('async function downloadTodayLog(options)');
  const end=html.indexOf('\nfunction downloadBlob(',start);
  const stored=[];
  const context={APP_MODE:false, IN_KAKAO:false, todayKey:()=> '2026-12-14',
    getTripEntriesByDate:async()=>[{date:'2026-12-14',time:'12:00:00',pos:'a'}],
    sessionStorage:{getItem:()=>''}, vehicle:'1', GNSS_LOG_HEADERS:[], TRAFFIC_PLACEHOLDER:'', gnssLogCols:()=>[],
    tripLogFileName:ext=>'test.'+ext, WebDrive:{enqueue:async (...args)=>stored.push(args),setStatus:()=>{}},
    loadXlsx:()=>Promise.resolve(null), XLSX_LOAD_TIMEOUT_MS:0, toast:()=>{},
    Blob, console, String, Promise, Date, setTimeout};
  vm.runInNewContext(html.slice(start,end)+'\nthis.run=downloadTodayLog;',context);
  await assert.rejects(context.run({webQueueId:'manual'}), /엑셀 기능을 불러오지 못했습니다/);
  assert.equal(stored.length,0);
});

test('수동 엑셀은 날짜와 무관하게 기록을 담고, 확인한 경우 내보낸 행만 삭제한다', async () => {
  const html=fs.readFileSync(require.resolve('../index.html'),'utf8');
  function func(name){
    const start=html.indexOf('async function '+name+'(');assert(start>=0);
    let depth=0;for(let i=html.indexOf('{',start);i<html.length;i++){
      if(html[i]==='{')depth++;else if(html[i]==='}'&&--depth===0)return html.slice(start,i+1);
    }throw Error(name);
  }
  async function scenario(accept,fail){
    const state={rows:[{_id:'001',date:'2026-12-13',time:'23:00',pos:'a'},{_id:'002',date:'2026-12-14',time:'09:00',pos:'b'}],sheet:null,asks:0};
    const ctx={APP_MODE:false,IN_KAKAO:false,todayKey:()=> '2026-12-14',appLogStore:()=>null,
      openTripDB:async()=>{throw Error('fallback')},K:{log:'log'},lsGet:()=>state.rows,lsSet:(_k,v)=>{state.rows=v;},
      sessionStorage:{getItem:()=>''},vehicle:'1',GNSS_LOG_HEADERS:[],TRAFFIC_PLACEHOLDER:'',gnssLogCols:()=>[],tripLogFileName:()=> 'test.xlsx',
      XLSX:{utils:{aoa_to_sheet:a=>{state.sheet=a;return {};},book_new:()=>({}),book_append_sheet:()=>{}},writeFile:()=>{if(fail)throw Error('저장 실패');}},
      confirm:()=>{state.asks++;state.rows.push({_id:'000',date:'2026-12-15',time:'10:00',pos:'new'});return accept;},
      renderLogCount:()=>{},toast:()=>{},alert:()=>{},console,String,Promise,Date,Set,Error};
    vm.runInNewContext(['getAllTripEntries','deleteExportedTripEntries','confirmAndDeleteExportedTrip','downloadTodayLog'].map(func).join('\n')+'\nthis.run=downloadTodayLog;',ctx);
    if(fail){await assert.rejects(ctx.run(),/엑셀 파일/);assert.equal(state.asks,0);assert.equal(state.rows.length,2);return;}
    await ctx.run();assert.deepEqual(Array.from(state.sheet.slice(3),r=>r[1]),['2026-12-13','2026-12-14']);assert.equal(state.asks,1);
    assert.deepEqual(state.rows.map(r=>r._id),accept?['000']:['001','002','000']);
  }
  await scenario(false,false);await scenario(true,false);await scenario(true,true);
});
