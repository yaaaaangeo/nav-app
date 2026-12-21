(function (root) {
  'use strict';
  const CLIENT_ID = '864428469037-s8le2dumo70rvei4rh64ldff9frou27h.apps.googleusercontent.com';
  const API_KEY = 'AIzaSyAintwtc7IFhuo_8BrjMqiHqGj2tAlHmsw';
  const APP_ID = '864428469037';
  const SCOPE = 'https://www.googleapis.com/auth/drive.file';
  const FOLDERS_KEY = 'nav-app-drive-vehicle-folders-v1';
  let token = '', expiresAt = 0, folder = '', connectedVehicle = '', running = false, queuedDuringFlush = false, lastResult = '아직 전송을 시도하지 않았습니다.';

  // 차량 키: '토레스 1호차' → '토레스1호차', '아이오닉 1호차' → '아이오닉1호차'.
  // 차종이 없던 예전 키('1호차' — 대기열·기억한 폴더에 남아 있을 수 있음)는 토레스로 읽는다.
  function vehicleKey(value) {
    const m = String(value || '').replace(/\s+/g, '').match(/^(.*?)(\d+)호차/);
    if (!m) throw new Error('먼저 차량을 선택해 주세요.');
    return (m[1] || '토레스') + m[2] + '호차';
  }
  function sameVehicle(stored, key) {
    try { return !!stored && vehicleKey(stored) === key; } catch (_) { return false; }
  }
  /** 토레스의 예전 키 ('토레스1호차' → '1호차') — 대기열·기억한 폴더에 남아 있을 수 있음. 다른 차종은 없음 */
  function legacyKey(key) { return key.indexOf('토레스') === 0 ? key.slice(3) : null; }
  /** 드라이브 폴더 이름: 차종 폴더(Torres·Ioniq) 아래의 'N호차' ('아이오닉1호차' → '1호차') */
  function numberFolder(key) { const m = key.match(/(\d+호차)$/); return m ? m[1] : key; }
  const ROOT_FOLDERS = { '토레스': 'Torres', '아이오닉': 'Ioniq' };
  /** 차량 폴더 아래 주행기록을 두는 하위 폴더 (사람이 만들어 둔 이름) */
  const LOG_FOLDER = '2. 주행 기록';
  function modelOf(key) { return key.replace(/\d+호차$/, ''); }
  function rememberedFolders() {
    try { return JSON.parse(root.localStorage.getItem(FOLDERS_KEY) || '{}') || {}; } catch (_) { return {}; }
  }
  function rememberFolder(vehicle, id) {
    const saved = rememberedFolders(); saved[vehicle] = id;
    root.localStorage.setItem(FOLDERS_KEY, JSON.stringify(saved));
  }

  function database() {
    return new Promise((resolve, reject) => {
      const req = indexedDB.open('nav-app-drive-outbox', 1);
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
  async function enqueue(id, name, mime, data, vehicle) {
    const owner = vehicleKey(vehicle);
    if (/\.csv$/i.test(name || '')) throw new Error('주행기록은 엑셀(.xlsx) 파일로만 전송합니다.');
    await operation('readwrite', s => s.put({ id, name, mime, data, vehicle: owner }));
    lastResult = '파일을 기기의 전송 대기열에 저장했습니다.';
    if (running) queuedDuringFlush = true;
    if (folder && token && connectedVehicle === owner && Date.now() < expiresAt) flush().catch(report);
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
        const items = (await operation('readonly', s => s.getAll())).filter(item => sameVehicle(item.vehicle, connectedVehicle) && !/\.csv$/i.test(item.name || ''));
        if (!items.length) break;
        for (const item of items) {
          if (Date.now() >= expiresAt) throw new Error('로그인 만료');
          await send(item);
          await operation('readwrite', s => s.delete(item.id));
          count++;
        }
      }
      const blocked = (await operation('readonly', s => s.getAll())).filter(item => sameVehicle(item.vehicle, connectedVehicle) && /\.csv$/i.test(item.name || '')).length;
      if (count) lastResult = 'Drive로 ' + count + '개 파일을 전송했습니다.';
      else if (!silentEmpty) lastResult = blocked ? '이전 CSV 대기 파일은 전송하지 않습니다. 주행기록을 다시 보내 주세요.' : '폴더를 선택했습니다. 전송 대기 중인 파일은 없습니다.';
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
  async function useFolder(id, vehicle) {
    const meta = await request('https://www.googleapis.com/drive/v3/files/' + encodeURIComponent(id) + '?fields=id,name,mimeType,trashed,parents,capabilities(canAddChildren)');
    if (meta.trashed || meta.mimeType !== 'application/vnd.google-apps.folder' || !meta.capabilities || meta.capabilities.canAddChildren !== true)
      throw new Error('선택한 폴더에 기록을 추가할 수 없습니다.');
    // 고르는 폴더는 차량 폴더 안의 '2. 주행 기록' (Torres/1호차/2. 주행 기록) — 띄어쓰기·점은 달라도 된다
    const squash = v => String(v || '').replace(/[\s.·_\-]+/g, '');
    const where = (ROOT_FOLDERS[modelOf(vehicle)] ? ROOT_FOLDERS[modelOf(vehicle)] + '/' : '') + numberFolder(vehicle) + ' 안의 \'' + LOG_FOLDER + '\'';
    if (squash(meta.name) !== squash(LOG_FOLDER)) throw new Error(where + ' 폴더를 선택해 주세요.');
    // 다른 차량의 '2. 주행 기록' 을 고르지 않게, 부모 폴더 이름을 읽을 수 있으면 확인한다 (읽을 수 없으면 넘어간다)
    if (meta.parents && meta.parents[0]) {
      let parentName = null;
      try { parentName = String((await request('https://www.googleapis.com/drive/v3/files/' + encodeURIComponent(meta.parents[0]) + '?fields=name')).name || ''); }
      catch (_) { parentName = null; }
      if (parentName && squash(parentName) !== numberFolder(vehicle) && squash(parentName) !== vehicle)
        throw new Error(parentName.trim() + ' 폴더가 아니라 ' + where + ' 폴더를 선택해 주세요.');
    }
    rememberFolder(vehicle, meta.id);
    folder = meta.id; connectedVehicle = vehicle;
    if (root.webDriveNotice) root.webDriveNotice(vehicle + ' 폴더에 연결했습니다.');
    flush().catch(report);
  }
  function connect(selectedVehicle) {
    const requestedVehicle = vehicleKey(selectedVehicle);
    if (running) throw new Error('전송이 진행 중입니다. 완료 후 다시 연결해 주세요.');
    if (!root.google || !google.accounts || !root.gapi) throw new Error('Google 연결을 불러오는 중입니다. 잠시 후 다시 눌러 주세요.');
    token = ''; expiresAt = 0; folder = ''; connectedVehicle = '';
    // requestAccessToken must be called directly from a user gesture.
    const client = google.accounts.oauth2.initTokenClient({ client_id: CLIENT_ID, scope: SCOPE,
      callback: async response => {
        if (response.error || !response.access_token) return report(new Error(response.error || '로그인 실패'));
        token = response.access_token; expiresAt = Date.now() + Math.max(0, Number(response.expires_in || 0) - 60) * 1000;
        const saved = rememberedFolders();
        const previous = saved[requestedVehicle] || (legacyKey(requestedVehicle) && saved[legacyKey(requestedVehicle)]);
        if (previous) {
          try { await useFolder(previous, requestedVehicle); return; }
          catch (e) {
            const msg = String(e && e.message || '');
            if (!/Drive HTTP (403|404)|폴더/.test(msg)) { report(e); return; }
            if (root.webDriveNotice) root.webDriveNotice('기억한 폴더에 접근할 수 없어 다시 선택합니다.');
          }
        }
        gapi.load('picker', { callback: () => {
          const view = new google.picker.DocsView(google.picker.ViewId.FOLDERS)
            .setIncludeFolders(true).setSelectFolderEnabled(true).setMode(google.picker.DocsViewMode.LIST);
          new google.picker.PickerBuilder().addView(view).setOAuthToken(token).setDeveloperKey(API_KEY).setAppId(APP_ID)
            .setTitle(requestedVehicle + ' — ' + numberFolder(requestedVehicle) + ' 안의 \'' + LOG_FOLDER + '\' 폴더 선택').setCallback(data => {
              if (data.action !== google.picker.Action.PICKED || !data.docs || !data.docs[0]) return;
              useFolder(data.docs[0].id, requestedVehicle).catch(e => {
                lastResult = String(e && e.message || '폴더 확인에 실패했습니다.');
                if (root.webDriveNotice) root.webDriveNotice(lastResult);
              });
            }).build().setVisible(true);
        }, onerror: () => report(new Error('폴더 선택 화면 로드 실패')) });
      }, error_callback: e => report(new Error(e.type || '로그인 취소')) });
    client.requestAccessToken({ prompt: '' });
  }
  async function status(selectedVehicle) {
    const requestedVehicle = vehicleKey(selectedVehicle);
    const items = await operation('readonly', s => s.getAll());
    const pending = items.filter(x => sameVehicle(x.vehicle, requestedVehicle) && !/\.csv$/i.test(x.name || ''));
    return { queued: pending.length, pendingNames: pending.map(x => x.name),
      blockedCsv: items.filter(x => sameVehicle(x.vehicle, requestedVehicle) && /\.csv$/i.test(x.name || '')).length,
      unassigned: items.filter(x => !x.vehicle).length,
      connected: !!folder && !!token && connectedVehicle === requestedVehicle && Date.now() < expiresAt, running, lastResult };
  }
  function setStatus(message) { lastResult = message; }
  root.WebDrive = { connect, enqueue, flush, status, setStatus };
})(window);
