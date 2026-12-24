'use strict';
// Real browser, isolated .invalid host and IndexedDB. No production access or native signing.
const A=require('node:assert/strict'),fs=require('node:fs'),{test}=require('node:test'),{chromium}=require('playwright');
const {asset,C,catalog,stored,now}=require('./test_flashcards_study.cjs');
const origin='https://flashcards-recovery.invalid', path='/reader-flashcards-local';
const clone=x=>structuredClone(x);
const deck={id:'custom:recovery',name:'合成復旧',source:'custom',rows:[{species:'clefable',fast:['FAIRY_WIND'],charged:['MYSTICAL_FIRE']}],extra:[],excluded:[]};
// The study helpers execute in a Node VM. Clone to host-realm plain data before exact IndexedDB comparisons.
const card=clone(C.deckCards(deck,catalog).items[0]), review=clone(Object.values(stored([card],false,now)));
function futureCorrupt(){const p=clone(catalog);p.timestamp='2026-12-31 12:00:00';p.retrieved='2026-12-31';p.species={quagsire:p.species.quagsire};p.revision='b'.repeat(64);return p;}
const full=clone(catalog);full.revision='b'.repeat(64); // deliberately same revision as corrupt cache
const added=clone(full);added.timestamp='2026-12-24 12:00:00';added.retrieved='2026-12-24';added.revision='c'.repeat(64);added.sources.sha256['gamemaster.json']='f'.repeat(64);added.species.synthetic_new=clone(added.species.clefable);
for(const width of [320,390])test('recovery flow '+width+'px',{timeout:90000},async()=>{
 const browser=await chromium.launch({headless:true,chromiumSandbox:true});
 try{
  for(const activeCase of [false,true]){
   const ctx=await browser.newContext({viewport:{width,height:844},isMobile:true,hasTouch:true,deviceScaleFactor:1,serviceWorkers:'block'});
   const requests=[],errors=[];let response=activeCase?full:204;
   try{
    await ctx.route('**/*',async r=>{
     const u=new URL(r.request().url());if(u.origin!==origin)return r.abort();
     if(u.pathname==='/seed')return r.fulfill({contentType:'text/html',body:'<!doctype html><title>Fixture</title>'});
     if(u.pathname===path)return r.fulfill({contentType:'text/html; charset=utf-8',body:asset});
     if(u.pathname==='/reader-api/v1/flashcards'){requests.push(r.request().headers());return typeof response==='number'?r.fulfill({status:response}):r.fulfill({json:response});}
     if(u.pathname.startsWith('/app-api/'))return r.fulfill({status:401});
     return r.abort();
    });
    await ctx.addInitScript(()=>{
     window.FlashcardAndroid={isEnabled:()=>false,notificationHour:()=>18,setSchedule:()=>{},exportBackup:()=>{}};
     window.testRead=(store,key)=>new Promise((resolve,reject)=>{const o=indexedDB.open('pokemon-move-flashcards',1);o.onerror=()=>reject(o.error);o.onsuccess=()=>{const db=o.result,tx=db.transaction(store),r=key===null?tx.objectStore(store).getAll():tx.objectStore(store).get(key);tx.oncomplete=()=>db.close();r.onerror=()=>reject(r.error);r.onsuccess=()=>resolve(r.result);};});
     window.testWrite=(kv,reviews)=>new Promise((resolve,reject)=>{const o=indexedDB.open('pokemon-move-flashcards',1);o.onupgradeneeded=()=>{o.result.createObjectStore('kv');o.result.createObjectStore('reviews');};o.onerror=()=>reject(o.error);o.onsuccess=()=>{const db=o.result,tx=db.transaction(['kv','reviews'],'readwrite');for(const [k,v] of Object.entries(kv))tx.objectStore('kv').put(v,k);for(const v of reviews)tx.objectStore('reviews').put(v,v.id);tx.oncomplete=()=>{db.close();resolve();};tx.onerror=()=>reject(tx.error);};});
    });
    const page=await ctx.newPage();page.on('pageerror',e=>errors.push(e.message));
    const corrupt=futureCorrupt(),active=activeCase?{deck:deck.id,index:0,mode:'deck',cap:10,grades:[],cards:[{...card,species:'synthetic_new'}]}:null;
    await page.goto(origin+'/seed');
    await page.evaluate(([catalog,deck,review,session])=>window.testWrite({catalog,decks:[deck],session,undo:null,catalogChecked:12345},review),[corrupt,deck,review,active]);
    await page.goto(origin+path);await page.locator('#home').waitFor({state:'visible'});
    const text=(selector,needle)=>page.waitForFunction(([s,n])=>document.querySelector(s)?.textContent.includes(n),[selector,needle]);
    const db=()=>page.evaluate(async()=>Promise.all([window.testRead('kv','catalog'),window.testRead('kv','decks'),window.testRead('reviews',null),window.testRead('kv','catalogChecked'),window.testRead('kv','session'),window.testRead('kv','catalogRecoveryOriginal')]));
    await text('#catalogSyncStatus',activeCase?'途中の学習':'内蔵版');
    A.equal(requests.length,1);A.equal(requests[0]['if-none-match'],undefined);
    const before=await db();A.deepEqual(before[0],corrupt);A.equal(before[3],12345);A.deepEqual(before[4],active);A.deepEqual(before[2],review);
    await page.locator('#deck').selectOption(deck.id);await text('#deckInfo','1枚');
    if(activeCase){A.equal(await page.locator('#resume').isDisabled(),true);A.equal(await page.locator('#start').isDisabled(),true);}
    const checkWidth=async stage=>{
     const measured=await page.evaluate(()=>({width:innerWidth,scroll:document.documentElement.scrollWidth,overflow:[...document.querySelectorAll('main *')].filter(e=>e.getClientRects().length&&e.getBoundingClientRect().right>document.documentElement.clientWidth+.5).map(e=>({id:e.id,tag:e.tagName,right:e.getBoundingClientRect().right})).slice(0,12)}));
     A.deepEqual([measured.width,measured.scroll],[width,width],stage+': '+JSON.stringify(measured));
    };
    await checkWidth('home');
    const panel=page.locator('#syncPanel');
    if(!(await panel.evaluate(e=>e.open)))await panel.locator('summary').tap();
    await checkWidth('sync panel');
    await page.locator('#sync').waitFor({state:'visible'});
    fs.mkdirSync('qa-flashcards-recovery',{recursive:true});await page.locator('#catalogSyncStatus').scrollIntoViewIfNeeded();
    await page.screenshot({path:'qa-flashcards-recovery/'+width+'-'+(activeCase?'active':'cache')+'-held.png'});
    response=activeCase?added:full;await page.locator('#sync').tap();await text('#catalogSyncStatus','復旧しました');
    A.equal(requests.length,2);A.equal(requests[1]['if-none-match'],undefined);
    const after=await db();A.equal(after[0].revision,response.revision);A.deepEqual(after[5],corrupt);A.deepEqual(after[4],active);A.deepEqual(after[2],before[2]);
    A.deepEqual(after[1].find(d=>d.id===deck.id),deck);A.ok(after[3]>12345);
    if(activeCase){A.equal(await page.locator('#resume').isDisabled(),false);await page.locator('#resume').tap();await text('#progress','1 / 1');await page.screenshot({path:'qa-flashcards-recovery/'+width+'-active-repaired.png'});}
    else{
     const invalid=clone(full);invalid.revision='d'.repeat(64);invalid.timestamp='2026-12-25 12:00:00';invalid.retrieved='2026-12-25';invalid.sources.sha256['rankings-1500.json']='e'.repeat(64);invalid.leagues[0].rows[10]=clone(invalid.leagues[0].rows[0]);response=invalid;
     await page.locator('#sync').tap();await text('#catalogSyncStatus','更新できませんでした');A.deepEqual(await db(),after);
     await page.screenshot({path:'qa-flashcards-recovery/'+width+'-cache-repaired.png'});
    }
    A.deepEqual(errors,[]);
   }finally{await ctx.close();}
  }
 }finally{await browser.close();}
});
