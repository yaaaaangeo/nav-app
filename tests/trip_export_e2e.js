'use strict';
// Isolated Electron profile: exercises the real browser IndexedDB, never user data.
const {app,BrowserWindow}=require('electron');
const fs=require('fs'),os=require('os'),path=require('path'),assert=require('assert');
app.setPath('userData',fs.mkdtempSync(path.join(os.tmpdir(),'nav-trip-export-test-')));
app.disableHardwareAcceleration();
app.whenReady().then(async()=>{
  const win=new BrowserWindow({show:false,webPreferences:{contextIsolation:false,nodeIntegration:false}});
  try{
    await win.loadFile(path.join(__dirname,'../index.html'));
    const result=await win.webContents.executeJavaScript(`(async()=>{
      const db=await openTripDB(); await new Promise((resolve,reject)=>{const t=db.transaction(TRIP_STORE,'readwrite');t.objectStore(TRIP_STORE).clear();t.oncomplete=resolve;t.onerror=()=>reject(t.error);});
      await addTripEntry({_id:'001',date:'2026-12-13',time:'12:00',pos:'a'});
      await addTripEntry({_id:'002',date:'2026-12-14',time:'12:00',pos:'b'});
      let sheet,answer=false;
      window.confirm=()=>answer;
      window.XLSX={utils:{aoa_to_sheet:a=>{sheet=a;return {};},book_new:()=>({}),book_append_sheet:()=>{}},writeFile:()=>{}};
      await downloadTodayLog(); const first=sheet.slice(3).map(r=>r[1]);const afterCancel=await countAllTripEntries();
      const snapshot=(await getAllTripEntries()).map(r=>r._id);
      await addTripEntry({_id:'000',date:'2026-12-15',time:'12:00',pos:'c'});
      answer=true;await confirmAndDeleteExportedTrip(snapshot);
      const remaining=(await getAllTripEntries()).map(r=>r._id);
      return {first,afterCancel,remaining};
    })()`);
    assert.deepStrictEqual(result.first,['2026-12-13','2026-12-14']);
    assert.equal(result.afterCancel,2);assert.deepStrictEqual(result.remaining,['000']);
    console.log('PASS: actual IndexedDB export across dates, cancel and exact snapshot deletion');
    win.destroy();app.exit(0);
  }catch(err){console.error(err);win.destroy();app.exit(1);}
}).catch(err=>{console.error(err);app.exit(1);});
