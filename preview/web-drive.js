(function (root) {
  'use strict';
  const CLIENT_ID = '864428469037-s8le2dumo70rvei4rh64ldff9frou27h.apps.googleusercontent.com';
  const API_KEY = 'AIzaSyAintwtc7IFhuo_8BrjMqiHqGj2tAlHmsw';
  const APP_ID = '864428469037';
  const SCOPE = 'https://www.googleapis.com/auth/drive.file';
  let token = '', expiresAt = 0, folder = '', running = false, queuedDuringFlush = false, lastResult = '아직 전송을 시도하지 않았습니다.';

  function database() {
    return new Promise((resolve, reject) => {
      const req = indexedDB.open('nav-app-preview-drive-outbox', 1);
      req.onupgradeneeded = () => req.result.createObjectStore('files', { keyPath: 'id' });
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  }
  async function operation(mode, action) {
    const db = await database();
    return new Promise((resolve, reject) => {
      const tx = db.transaction('files', mode);
      const req = action(tx.objectStore('files'));
      let value;
      req.onsuccess = () => { value = req.result; };
      tx.oncomplete = () => { db.close(); resolve(value); };
      tx.onerror = tx.onabort = () => { db.close(); reject(tx.error || req.error); };
    });
  }
  async function enqueue(id, name, mime, data) {
    await operation('readwrite', s => s.put({ id, name, mime, data }));
    lastResult = '파일을 기기의 전송 대기열에 저장했습니다.';
    if (running) queuedDuringFlush = true;
    if (folder && token && Date.now() < expiresAt) flush().catch(report);
    else if (root.webDriveNotice) root.webDriveNotice('전송할 기록을 기기에 보관했습니다. 메뉴에서 Drive를 연결해 주세요.');
  }
  function report(error) {
    console.warn('Drive 전송 대기:', error);
    const code = String(error && error.message || '').match(/Drive HTTP \d{3}/);
    lastResult = '전송 실패' + (code ? ' (' + code[0] + ')' : '') + '. 기록은 기기에 남아 있습니다.';
    if (root.webDriveNotice) root.webDriveNotice(lastResult + ' 메뉴에서 전송 상태를 확인해 주세요.');
  }
  async function request(url, options) {
    const res = await fetch(url, { ...options, headers: { ...(options && options.headers), Authorization: 'Bearer ' + token } });
    if (!res.ok) throw new Error('Drive HTTP ' + res.status);
    return res.json();
  }
  async function send(item) {
    const q = "trashed = false and '" + folder.replace(/'/g, "\\'") + "' in parents and appProperties has { key='navOutboxId' and value='" + item.id.replace(/'/g, "\\'") + "' }";
    const found = await request('https://www.googleapis.com/drive/v3/files?fields=files(id)&q=' + encodeURIComponent(q));
    if (found.files && found.files.length) return;
    const meta = { name: item.name, parents: [folder], appProperties: { navOutboxId: item.id } };
    const boundary = 'navapp-' + crypto.randomUUID();
    const body = new Blob(['--' + boundary + '\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n', JSON.stringify(meta),
      '\r\n--' + boundary + '\r\nContent-Type: ' + item.mime + '\r\n\r\n', item.data, '\r\n--' + boundary + '--\r\n'], { type: 'multipart/related; boundary=' + boundary });
    await request('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id', { method: 'POST', body });
  }
  async function flush(silentEmpty) {
    if (running || !folder || !token || Date.now() >= expiresAt) return;
    running = true;
    let succeeded = false;
    try {
      let count = 0;
      while (true) {
        const items = await operation('readonly', s => s.getAll());
        if (!items.length) break;
        for (const item of items) {
          if (Date.now() >= expiresAt) throw new Error('로그인 만료');
          await send(item);
          await operation('readwrite', s => s.delete(item.id));
          count++;
        }
      }
      if (count) lastResult = 'Drive로 ' + count + '개 파일을 전송했습니다.';
      else if (!silentEmpty) lastResult = '폴더를 선택했습니다. 전송 대기 중인 파일은 없습니다.';
      if (root.webDriveNotice && (count || !silentEmpty)) root.webDriveNotice(lastResult);
      succeeded = true;
    } finally {
      running = false;
      if (succeeded && queuedDuringFlush) {
        queuedDuringFlush = false;
        flush(true).catch(report);
      }
    }
  }
  function connect() {
    if (running) throw new Error('전송이 진행 중입니다. 완료 후 다시 연결해 주세요.');
    if (!root.google || !google.accounts || !root.gapi) throw new Error('Google 연결을 불러오는 중입니다. 잠시 후 다시 눌러 주세요.');
    token = ''; expiresAt = 0; folder = '';
    // requestAccessToken must be called directly from a user gesture.
    const client = google.accounts.oauth2.initTokenClient({ client_id: CLIENT_ID, scope: SCOPE,
      callback: response => {
        if (response.error || !response.access_token) return report(new Error(response.error || '로그인 실패'));
        token = response.access_token; expiresAt = Date.now() + Math.max(0, Number(response.expires_in || 0) - 60) * 1000;
        gapi.load('picker', { callback: () => {
          const view = new google.picker.DocsView(google.picker.ViewId.FOLDERS)
            .setIncludeFolders(true).setSelectFolderEnabled(true).setMode(google.picker.DocsViewMode.LIST);
          new google.picker.PickerBuilder().addView(view).setOAuthToken(token).setDeveloperKey(API_KEY).setAppId(APP_ID)
            .setTitle('주행 기록을 보낼 공유 폴더 선택').setCallback(data => {
              if (data.action !== google.picker.Action.PICKED || !data.docs || !data.docs[0]) return;
              folder = data.docs[0].id;
              if (root.webDriveNotice) root.webDriveNotice('Drive 폴더를 선택했습니다. 전송 대기 목록을 확인합니다.');
              flush().catch(report);
            }).build().setVisible(true);
        }, onerror: () => report(new Error('폴더 선택 화면 로드 실패')) });
      }, error_callback: e => report(new Error(e.type || '로그인 취소')) });
    client.requestAccessToken({ prompt: '' });
  }
  async function status() {
    const items = await operation('readonly', s => s.getAll());
    return { queued: items.length, connected: !!folder && !!token && Date.now() < expiresAt, running, lastResult };
  }
  function setStatus(message) { lastResult = message; }
  root.WebDrive = { connect, enqueue, flush, status, setStatus };
})(window);
