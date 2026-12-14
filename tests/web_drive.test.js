const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const { webcrypto } = require('node:crypto');

function fixture() {
  const records = new Map(), requests = [], notices = [];
  let tokenCallback, pickerCallback, failUpload = false, existing = false;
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
    setTitle(){return this;} setCallback(cb){pickerCallback=cb; return this;} build(){return {setVisible(){}};} }
  const google = { accounts: { oauth2: { initTokenClient(opts) { tokenCallback=opts.callback; return {requestAccessToken(){}}; } } },
    picker: { DocsView, PickerBuilder, ViewId: {FOLDERS: 1}, DocsViewMode: {LIST: 1}, Action: {PICKED: 'picked'} } };
  const window = { google, gapi: { load(name, opts) { opts.callback(); } }, webDriveNotice: msg => notices.push(msg) };
  const fetch = async (url, options) => { requests.push({url, options});
    if (url.includes('/upload/')) return {ok: !failUpload, status: 503, json: async () => ({id:'uploaded'})};
    return {ok:true, json: async () => ({files: existing ? [{id:'already'}] : []})}; };
  vm.runInNewContext(fs.readFileSync(require.resolve('../web-drive.js'), 'utf8'),
    { window, google, gapi: window.gapi, indexedDB, fetch, crypto: webcrypto, Blob, console, setTimeout });
  return { drive: window.WebDrive, records, requests, notices,
    fail(value) { failUpload=value; }, existing(value) { existing=value; },
    connect() { window.WebDrive.connect(); tokenCallback({access_token:'test', expires_in:3600}); pickerCallback({action:'picked', docs:[{id:'folder'}]}); } };
}
const tick = () => new Promise(r => setTimeout(r, 30));

test('오프라인 전송은 대기열에 보존하고 연결하면 선택한 폴더에 보낸다', async () => {
  const f=fixture();
  await f.drive.enqueue('result-1','result.json','application/json',new Blob(['{}']));
  assert.equal(f.records.size,1); assert.equal(f.requests.length,0);
  f.connect(); await tick();
  assert.equal(f.records.size,0);
  const upload=f.requests.find(r => r.url.includes('/upload/'));
  assert.ok(upload);
  assert.match(await upload.options.body.text(), /"parents":\["folder"\]/);
});

test('전송 실패 시 남겨두고 같은 파일이 이미 있으면 중복 생성하지 않는다', async () => {
  const f=fixture(); f.fail(true);
  await f.drive.enqueue('result-2','result.json','application/json',new Blob(['{}']));
  f.connect(); await tick(); assert.equal(f.records.size,1);
  f.existing(true); f.fail(false); await f.drive.flush();
  assert.equal(f.records.size,0);
  assert.equal(f.requests.filter(r => r.url.includes('/upload/')).length,1);
});

test('자정을 넘긴 주행 기록은 양쪽 날짜를 보존하고 GPS 파일을 대기열에 넣는다', async () => {
  const html=fs.readFileSync(require.resolve('../index.html'),'utf8');
  const start=html.indexOf('async function downloadTodayLog(options)');
  const end=html.indexOf('\nasync function clearTodayLog()', start);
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
