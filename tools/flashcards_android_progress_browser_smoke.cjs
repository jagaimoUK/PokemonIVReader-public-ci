'use strict';
// Compare two actual bundled UIs with the shared SQLite contract, fake native
// transport, and no live browser/provider/app traffic.
const assert=require('node:assert/strict');
const fs=require('node:fs'),os=require('node:os'),path=require('node:path');
const {spawn}=require('node:child_process');
const readline=require('node:readline');
const {chromium}=require('playwright');
const {asset,catalog,C,fixture,now}=require('./test_flashcards_study.cjs');
const webRoot=process.env.FLASHCARDS_SYNC_WEB_CHECKOUT;
if(!webRoot)throw Error('Set FLASHCARDS_SYNC_WEB_CHECKOUT to the scoped private Web checkout');
const PAGE='/reader-flashcards-local';
const A='https://pokemoniv-production.up.railway.app',W='https://pokemoniv-web.duckdns.org';
const K='studySyncV1';
const safeScope='a'.repeat(64),otherScope='b'.repeat(64);
const code='fc1p.'+'x'.repeat(43);
const newCode='fc1p.'+'y'.repeat(43);
const foreignCode='fc1p.'+'z'.repeat(43);
const resumeCode='fc1p.'+'r'.repeat(43);
const webAsset=['BOOTSTRAP','CORE','SYNC_CORE','SYNC_UI','UI'].reduce((out,k)=>{
 const files={CORE:'flashcards_core.js',SYNC_CORE:'flashcards_sync_core.js',SYNC_UI:'flashcards_sync_ui.js',UI:'flashcards_ui.js'};
 return out.replace('/*'+k+'*/',()=>k==='BOOTSTRAP'?'window.FLASHCARD_BOOTSTRAP='+JSON.stringify(catalog)+';':
  fs.readFileSync(path.join(webRoot,files[k]),'utf8'));
},fs.readFileSync(path.join(webRoot,'flashcards.html'),'utf8'));
const py=`
import json,sys
from pathlib import Path
from pvpoke_flashcards_sync_store import FlashcardsSyncStore, FlashcardsSyncError
store=FlashcardsSyncStore(Path(sys.argv[1]))
for line in sys.stdin:
 try:
  v=json.loads(line); request=v["operation"]
  response=store.sync(v.get("owner","synthetic-owner"),request)
  print(json.dumps(dict(status=200,value=response)),flush=True)
 except FlashcardsSyncError as e:
  print(json.dumps(dict(status=e.status,error=e.code)),flush=True)
`;
function backend(folder) {
 const p=spawn('python',['-B','-c',py,path.join(folder,'progress.sqlite3')],{
  cwd:webRoot,stdio:['pipe','pipe','inherit']});
 const fifo=[];const lines=readline.createInterface({input:p.stdout});
 lines.on('line',l=>{const callback=fifo.shift();try{callback.ok(JSON.parse(l));}catch(e){callback.fail(e);}});
 p.on('exit',n=>{for(const f of fifo.splice(0))f.fail(Error('synthetic sqlite '+n));});
 return {p,request(operation){return new Promise((ok,fail)=>{fifo.push({ok,fail});p.stdin.write(JSON.stringify({operation})+'\n');});}};
}
async function scenario(browser,width){
 const folder=fs.mkdtempSync(path.join(os.tmpdir(),'flashcards-native-browser-'));
 const server=backend(folder), requests=[], nativeOps=[], wireWeb=[], errors=[];
 const android=await browser.newContext({viewport:{width,height:844},isMobile:true,hasTouch:true});
 const web=await browser.newContext({viewport:{width,height:844},isMobile:true,hasTouch:true});
 let offline=false,loseAck=false,revoked=false,paired=false,scope=safeScope;
 const vstate=()=>paired?{connected:true,scope,expiresAt:Math.floor(now/1000)+30*86400}:{connected:false};
 const ok=(value)=>({ok:true,status:200,value});
 const fail=(status,error)=>({ok:false,status,error});
 async function talk(body,client){
  if(body.op!=='sync')throw Error('expected sync');
  const {op,scope:ownerScope,...data}=body;assert.equal(ownerScope,safeScope);(client==='Android'?nativeOps:wireWeb).push(Object.assign({client},data));
  return server.request(data);
 }
 await android.exposeBinding('testNativeProgress',async (_source,method,args)=>{
  if(method==='progressConnection')return ok(vstate());
  if(method==='disconnectProgress'){paired=false;return ok(vstate());}
  if(method==='pairProgress'){
   const c=args[0];
   assert.ok([code,newCode,foreignCode,resumeCode].includes(c));
   requests.push('redeem');
   if(offline)return fail(503,'offline');
   paired=true;scope=c===foreignCode?otherScope:safeScope;revoked=false;return ok(vstate());
  }
  if(method!=='syncProgress')throw Error('unknown bridge method');
  const box=JSON.parse(args[0]);
  requests.push('Android sync');
  if(offline)return fail(503,'offline');
  if(!paired||revoked){paired=false;return fail(401,'session_expired');}
  assert.equal(scope,safeScope,'must not turn another owner into a collector');
  const result=await talk(box,'Android');
  if(loseAck&&box.changes.length){loseAck=false;offline=true;return fail(503,'offline');}
  return result.status===200?ok(result.value):fail(result.status,result.error);
 });
 for(const [context,origin] of [[android,A],[web,W]]){
  await context.addInitScript(({stamp,reader})=>{
   window.testConfirm=true;window.testConfirmCalls=0;window.confirm=()=>{window.testConfirmCalls++;return window.testConfirm;};Date.now=()=>stamp;
   const dispatch=(method,id,...args)=>{void window.testNativeProgress(method,args).then(r=>window.__readerFlashcardProgressResult(id,JSON.stringify(r)));};
   if(reader)window.FlashcardAndroid={isEnabled:()=>false,notificationHour:()=>9,setSchedule:()=>{},exportBackup:()=>{},
    progressConnection:(id)=>dispatch('progressConnection',id),
    disconnectProgress:(id)=>dispatch('disconnectProgress',id),
    pairProgress:(id,c)=>dispatch('pairProgress',id,c),
    syncProgress:(id,b)=>dispatch('syncProgress',id,b)};
   window.studyRead=(store,key)=>new Promise((resolve,reject)=>{
    const req=indexedDB.open('pokemon-move-flashcards',1);req.onerror=()=>reject(req.error);req.onsuccess=()=>{
     const db=req.result,tx=db.transaction(store),get=tx.objectStore(store).get(key);
     get.onsuccess=()=>resolve(get.result??null);get.onerror=()=>reject(get.error);tx.oncomplete=()=>db.close();
    };
   });
   window.studySeed=([decks,legacy])=>new Promise((resolve,reject)=>{
    const req=indexedDB.open('pokemon-move-flashcards',1);
    req.onupgradeneeded=()=>{req.result.createObjectStore('kv');req.result.createObjectStore('reviews');};
    req.onsuccess=()=>{const db=req.result,tx=db.transaction('kv','readwrite'),kv=tx.objectStore('kv');
     kv.put(decks,'decks');kv.put(Date.now(),'catalogChecked');if(legacy)kv.put(legacy,'session');tx.oncomplete=()=>{db.close();resolve();};tx.onerror=()=>reject(tx.error);};
   });
  },{stamp:now,reader:context===android});
  await context.route('**/*',async r=>{
   const u=new URL(r.request().url());
   if(u.origin!==origin)throw Error('Cross-origin request prohibited in fixture');
   if(u.pathname==='/seed')return r.fulfill({contentType:'text/html',body:'<!doctype html><title>synthetic</title>'});
   if(u.pathname===(context===android?PAGE:'/flashcards'))return r.fulfill({contentType:'text/html; charset=utf-8',body:context===android?asset:webAsset});
   if(u.pathname==='/reader-api/v1/flashcards')return r.fulfill({status:304});
   if(u.pathname==='/app-api/flashcards'||u.pathname==='/app-api/session')return r.fulfill({status:401});
   assert.equal(context,web,'Android WebView must not open the CE progress HTTP path');
   assert.equal(u.pathname,'/app-api/flashcards-progress-web');
   const b=r.request().postDataJSON();
   if(b.op==='list')return r.fulfill({json:{scope:safeScope,connections:[]}});
   if(b.op==='pair')return r.fulfill({json:{pairing_code:code,expires_at:Math.floor(now/1000)+300}});
   const response=await talk(b,'Web');
   return r.fulfill({status:response.status,json:response.value||{error:response.error}});
  });
 }
 const a=await android.newPage(),w=await web.newPage();
 for(const p of [a,w])p.on('pageerror',e=>errors.push(e.message));
 const tap=(p,x)=>p.locator(x).tap({timeout:7000});
 const study=(p,store,key)=>p.evaluate(([s,k])=>window.studyRead(s,k),[store,key]);
 const waitDB=async(p,store,key,predicate,arg)=>{
  const until=Date.now()+9000;
  while(Date.now()<until){
   if(predicate(await study(p,store,key),arg))return;
   await new Promise(r=>setTimeout(r,50));
  }
  throw Error('fixture database state did not match: '+key+' '+predicate);
 };
 const state=p=>study(p,'kv',K);
 const waitState=(p,expr,arg)=>waitDB(p,'kv',K,expr,arg);
 const readReview=(p,id)=>study(p,'reviews',id);
 const waitGrade=(p,id,grade)=>waitDB(p,'reviews',id,(v,a)=>v?.lastCorrect===a,grade);
 const panel=async p=>{await p.locator('#home:not([hidden])').waitFor();if(await p.locator('#syncPanel').getAttribute('open')===null)await p.locator('#syncPanel > summary').tap();};
 const grade=async(p,id,right)=>{
  if(!(await p.locator('#answer').isVisible()))await tap(p,'#reveal');
  await tap(p,right?'#correct':'#again');await waitGrade(p,id,right);
 };
 const goHome=async p=>{if(!(await p.locator('#home').isVisible()))await tap(p,'#finishHome');await panel(p);};
 const begin=async(p,d)=>{await p.locator('#deck').selectOption(d);await tap(p,'#start');await p.locator('#reveal').waitFor();};
 const send=async p=>{await panel(p);await tap(p,'#progressSyncNow');};
 const pair=async(p,c)=>{await panel(p);await p.locator('#progressPairInput').fill(c);await tap(p,'#progressPairGo');};
 const waitCheck=(p,id)=>p.waitForFunction(s=>document.querySelector(s)?.getClientRects().length>0,id,{timeout:9000});
 try{
  const {deck:d}=fixture(5);
  const decks=d.rows.map((r,i)=>({...d,id:'meta:synthetic-'+i,name:'合成確認 '+(i+1),source:'meta',rows:[r]}));
  const ids=decks.map(deck=>C.key(C.deckCards(deck,catalog).items[0]));
  // Mimic an already-stored older card descriptor that the current catalog
  // enriches on load without altering its persisted session revision.
  const [species,fast,charged]=ids[0].split('|');
  const legacy={deck:decks[0].id,cards:[{species,fast,charged}],index:0,grades:[]};
  for(const [p,o,url] of [[a,A,PAGE],[w,W,'/flashcards']]){
   await p.goto(o+'/seed');await p.evaluate(input=>window.studySeed(input),[decks,p===a?legacy:null]);await p.goto(o+url);
   await p.locator('#home:not([hidden])').waitFor();await panel(p);
   const sizes=await p.evaluate(()=>{
    const screen=document.documentElement.clientWidth;
    return {w:[innerWidth,document.documentElement.scrollWidth], offenders:[...document.querySelectorAll('body *')].filter(e=>e.getClientRects().length&&e.getBoundingClientRect().right>screen+1).slice(0,15).map(e=>[
     e.tagName,e.id,e.className,Math.round(e.getBoundingClientRect().right)])};
   });
   assert.deepEqual(sizes.w,[width,width],o+': '+JSON.stringify(sizes));
  }
  assert.deepEqual(requests,[]);assert.equal((await server.request({since:0,changes:[]})).value.revision,0);
  await tap(w,'#progressEnable');await waitState(w,(v,a)=>v?.active===true);
  await tap(w,'#progressPairWeb');await w.locator('#progressPairOutput:not([hidden])').waitFor();assert.equal(await w.locator('#progressPairOutput').inputValue(),code);
  await a.evaluate(()=>window.testConfirm=false);
  await pair(a,code);await a.waitForFunction(()=>window.testConfirmCalls===1);
  await a.locator('#progressPairGo:not([disabled])').waitFor();assert.deepEqual(requests,[]);
  await a.evaluate(()=>window.testConfirm=true);
  await pair(a,code);await waitState(a,(v,a)=>v?.active===true);
  assert.equal((await state(a)).scope,safeScope);
  await waitState(a,(v,a)=>!!v?.last); // enrollment must settle before deliberately going offline.
  offline=true;
  assert.deepEqual(await study(a,'kv','session'),legacy);
  await a.locator('#deck').selectOption(decks[0].id);await tap(a,'#resume');await grade(a,ids[0],false);
  assert.equal(Object.keys((await state(a)).state.pending).length,1);
  await begin(w,decks[0].id);await grade(w,ids[0],true);await goHome(w);
  await waitState(w,(v,a)=>Object.keys(v?.state?.pending||{}).length===0 && v.state.cursor>=1);
  const before=nativeOps.length;
  await tap(a,'#undo');await waitDB(a,'reviews',ids[0],(v,a)=>v===null);
  assert.equal(Object.keys((await state(a)).state.pending).length,0);
  assert.equal(nativeOps.length,before); // pristine unsent creation + Undo must never emit a tombstone.
  await tap(a,'#homeBtn');await panel(a);offline=false;await send(a);
  await waitGrade(a,ids[0],true);
  assert.ok(nativeOps.slice(before).every(batch=>batch.changes.every(x=>x.id!==ids[0])));
  assert.equal((await readReview(w,ids[0])).lastCorrect,true);

  await begin(a,decks[1].id);await grade(a,ids[1],false);
  loseAck=true;
  await goHome(a);
  await waitState(a,(v,a)=>v?.state?.pending["review:"+a]?.sent===true,ids[1]);
  assert.equal((await server.request({since:0,changes:[]})).value.changes.find(v=>v.id===ids[1]).value.lastCorrect,false);
  await send(w);await waitGrade(w,ids[1],false);
  await begin(w,decks[1].id);await grade(w,ids[1],true);await goHome(w);
  await waitState(w,(v,a)=>Object.keys(v?.state?.pending||{}).length===0 && v.state.cursor>=3);
  await tap(a,'#resume');await tap(a,'#undo');await waitDB(a,'reviews',ids[1],(v,a)=>v===null);
  const pending=(await state(a)).state.pending['review:'+ids[1]];
  assert.ok(pending.sent&&pending.next.local.delete);
  await tap(a,'#homeBtn');await panel(a);offline=false;await send(a);
  await waitState(a,(v,a)=>!!v?.state?.conflicts["review:"+a],ids[1]);
  const attempts=nativeOps.flatMap(v=>v.changes.filter(x=>x.id===ids[1]));
  assert.equal(attempts.filter(op=>op.op_id===pending.wire.op_id).length,2);
  assert.equal(attempts.find(op=>op.delete).base_rev,2);
  assert.equal((await server.request({since:0,changes:[]})).value.changes.find(v=>v.id===ids[1]).value.lastCorrect,true);
  await a.getByRole('button',{name:'共有側の記録を使う',exact:true}).tap();
  await waitGrade(a,ids[1],true);await waitState(a,(v,a)=>Object.keys(v.state.conflicts).length===0);

  await begin(a,decks[2].id);await grade(a,ids[2],false);
  revoked=true;await goHome(a);await waitCheck(a,'#progressPairInput');
  const pre=await state(a);
  assert.equal(Object.keys(pre.state.pending).length,1);
  await pair(a,foreignCode);await a.locator('#progressPairGo:not([disabled])').waitFor();
  assert.equal((await readReview(a,ids[2])).lastCorrect,false);
  assert.equal(Object.keys((await state(a)).state.pending).length,1);
  await waitCheck(a,'#progressPairInput');
  await pair(a,newCode);
  await waitState(a,(v,a)=>Object.keys(v?.state?.pending||{}).length===0 && v.state.cursor>=4);
  await send(w);await waitGrade(w,ids[2],false);

  // A real editor write uses the same atomically queued transport in both directions.
  await tap(a,'#create');await a.locator('#deckName').fill('同期テスト自作デッキ');await tap(a,'#saveDeck');
  await a.locator('#deck option').filter({hasText:'同期テスト自作デッキ'}).waitFor({state:'attached'});
  const created=await a.locator('#deck').inputValue();assert.match(created,/^custom:/);
  await waitState(a,(v,a)=>!!v.state.pending["deck:"+a],created);
  await send(a);await waitState(a,(v,a)=>!v.state.pending["deck:"+a],created);
  await send(w);await w.locator('#deck option[value="'+created+'"]').waitFor({state:'attached'});
  await w.locator('#deck').selectOption(created);await tap(w,'#edit');await w.locator('#deckName').fill('同じデッキをWebで編集');
  await tap(w,'#saveDeck');await send(w);await waitState(w,(v,a)=>!v.state.pending["deck:"+a],created);
  await send(a);await a.locator('#deck option').filter({hasText:'同じデッキをWebで編集'}).waitFor({state:'attached'});

  // Consent is checked before overwriting a local row or appending its import.
  const localCustom=(await study(a,'kv','decks')).find(d=>d.id===created);
  const imported={version:1,decks:[{...localCustom,name:'明示的に復元した自作デッキ'}],
   reviews:[{...(await readReview(a,ids[0])),lastCorrect:false}]};
  const chooser=a.locator('#restore'), bytes=Buffer.from(JSON.stringify(imported));
  const importFile={name:'fixture.json',mimeType:'application/json',buffer:bytes};
  await a.evaluate(()=>{window.testConfirm=false;window.testConfirmCalls=0;});
  await chooser.setInputFiles(importFile);
  await a.waitForFunction(()=>window.testConfirmCalls===1&&document.querySelector('#restore').files.length===0);
  assert.equal((await readReview(a,ids[0])).lastCorrect,true);
  await a.evaluate(()=>window.testConfirm=true);
  await chooser.setInputFiles(importFile);await waitGrade(a,ids[0],false);
  await waitState(a,(v,id)=>!!v.state.pending['deck:'+id],created);
  await send(a);await waitState(a,(v,a)=>Object.keys(v?.state?.pending||{}).length===0);
  await send(w);await waitGrade(w,ids[0],false);
  await w.locator('#deck option').filter({hasText:'明示的に復元した自作デッキ'}).waitFor({state:'attached'});

  await tap(a,'#progressPause');await waitState(a,(v,a)=>v?.active===false);
  assert.equal((await readReview(a,ids[2])).lastCorrect,false);
  const pausedNetwork=nativeOps.length;
  await begin(a,decks[3].id);await grade(a,ids[3],true);await goHome(a);
  await waitState(a,(v,id)=>!v.active&&!!v.state.pending['review:'+id],ids[3]);
  assert.equal(nativeOps.length,pausedNetwork);
  await pair(a,resumeCode);
  await waitState(a,(v,a)=>v.active&&Object.keys(v.state.pending).length===0);
  await send(w);await waitGrade(w,ids[3],true);

  // Same real Android origin in two WebView-shaped tabs shares IndexedDB.
  // The second UI has an old copy of the active card/session and must not
  // write a contradictory grade or reuse the now-stale Undo as a fresh edit.
  await begin(a,decks[4].id);
  const a2=await android.newPage();a2.on('pageerror',e=>errors.push(e.message));
  await a2.goto(A+PAGE);await a2.locator('#home:not([hidden])').waitFor();await tap(a2,'#resume');
  await tap(a2,'#reveal');
  await grade(a,ids[4],true);
  await tap(a2,'#again');
  await a2.locator('#status').getByText(/保存できませんでした/).waitFor();
  assert.equal((await readReview(a,ids[4])).lastCorrect,true);
  assert.equal((await state(a)).state.pending['review:'+ids[4]]?.wire.value.lastCorrect,true);
  await a2.reload();await a2.locator('#home:not([hidden])').waitFor();
  await a2.locator('#deck').selectOption(decks[4].id);await tap(a2,'#resume');
  await tap(a,'#undo');await waitDB(a,'reviews',ids[4],(v,a)=>v===null);await grade(a,ids[4],false);
  await tap(a2,'#undo');
  await a2.waitForFunction(()=>document.getElementById('status').textContent.includes('記録を戻せませんでした'));
  assert.equal((await readReview(a,ids[4])).lastCorrect,false);
  await a2.close();await goHome(a);

  // While the first Android editor is open, another view can apply a Web edit.
  // The stale name edit must be rejected without replacing the newer row or
  // sending stale deck data under a fresh base revision.
  await a.locator('#deck').selectOption(created);await tap(a,'#edit');await a.locator('#deckName').fill('古い下書き');
  await w.locator('#deck').selectOption(created);await tap(w,'#edit');await w.locator('#deckName').fill('Webの新しい名前');
  await tap(w,'#saveDeck');await send(w);await waitState(w,(v,a)=>!v.state.pending["deck:"+a],created);
  const a3=await android.newPage();a3.on('pageerror',e=>errors.push(e.message));
  await a3.goto(A+PAGE);await a3.locator('#home:not([hidden])').waitFor();
  await send(a3);await a3.locator('#deck option').filter({hasText:'Webの新しい名前'}).waitFor({state:'attached'});
  await tap(a,'#saveDeck');await a.locator('#status').getByText(/保存できません/).waitFor();
  assert.equal((await study(a,'kv','decks')).find(d=>d.id===created).name,'Webの新しい名前');
  assert.ok(!(await state(a)).state.pending['deck:'+created]);
  await a3.close();

  assert.deepEqual(errors,[]);
  console.log(width,'actual Android bundle + Web UI + SQLite, mocked native transport: consent, both sync directions, offline Undo, ambiguous ack conflict and scoped re-pair PASS');
 }catch(e){
  for(const [n,p] of [['Android',a],['Web',w]])console.error(n,await p.locator('#progressSyncStatus').textContent().catch(()=>null),await p.locator('#status').textContent().catch(()=>null));
  throw e;
 }finally{
  await android.close();await web.close();
  server.p.stdin.end();if(server.p.exitCode===null)await new Promise(r=>server.p.once('exit',r));fs.rmSync(folder,{force:true,recursive:true});
 }
}
(async()=>{const browser=await chromium.launch({headless:true,executablePath:process.env.STRATEGY_CHROMIUM_PATH,args:['--no-sandbox','--disable-dev-shm-usage']});
 try{for(const width of process.argv[2]?[+process.argv[2]]:[320,390])await scenario(browser,width);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
