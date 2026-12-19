'use strict';
// Run using existing Playwright and Chromium binaries; no package install or live requests.
// NODE_PATH=/path/to/node_modules STRATEGY_CHROMIUM_PATH=/path/to/chromium node tools/flashcards_android_browser_smoke.cjs
const assert = require('node:assert/strict');
const {chromium} = require('playwright');
const {asset,C,catalog,fixture,stored,now} = require('./test_flashcards_study.cjs');

async function scenario(browser,width) {
  const sameOrigin='https://pokemoniv-production.up.railway.app';
  const homePath='/reader-flashcards-local';
  const context=await browser.newContext({viewport:{width,height:844},deviceScaleFactor:1,isMobile:true,hasTouch:true});
  const requests=[],errors=[];
  const stale=structuredClone(catalog);stale.timestamp='2026-10-01 00:00:00';stale.retrieved='2026-10-01';stale.revision='a'.repeat(64);
  stale.species.clefable.charged=stale.species.clefable.charged.filter(id=>id!=='MYSTICAL_FIRE');
  const newer=structuredClone(catalog);newer.timestamp='2026-12-25 00:00:00';newer.retrieved='2026-12-25';newer.revision='b'.repeat(64);
  let catalogResponse='same', privateResponse='unauthorized';
  newer.decks.push({id:'meta:legacy',source:'meta',name:'Non-public test deck',rows:[]});
  await context.route('**/*',async r=>{
    const u=new URL(r.request().url());requests.push(u.origin+u.pathname);
    if(u.origin!==sameOrigin)return r.abort();
    if(u.pathname==='/__android_fixture__')return r.fulfill({contentType:'text/html',body:'<!doctype html><title>Synthetic fixture</title>'});
    if(u.pathname===homePath)return r.fulfill({contentType:'text/html; charset=utf-8',body:asset});
    if(u.pathname==='/reader-api/v1/flashcards'){
      if(catalogResponse==='empty')return r.fulfill({json:{...newer,revision:'c'.repeat(64),species:{},moves:{},decks:[],leagues:[]}});
      if(catalogResponse==='bad-date')return r.fulfill({json:{...newer,revision:'d'.repeat(64),timestamp:'2026-02-30 00:00:00'}});
      if(catalogResponse==='bad-pool')return r.fulfill({json:{...newer,revision:'e'.repeat(64),species:{...newer.species,clefable:{...newer.species.clefable,charged:['ABSENT_MOVE']}}}});
      if(catalogResponse==='stale')return r.fulfill({json:stale});
      if(catalogResponse==='newer')return r.fulfill({json:newer});
      if(catalogResponse==='offline')return r.fulfill({status:503});
      return r.fulfill({status:204});
    }
    if(u.pathname==='/app-api/session')return privateResponse==='unauthorized'?r.fulfill({status:401}):r.fulfill({json:{ok:true}});
    if(u.pathname==='/app-api/flashcards'){
      if(privateResponse==='unavailable')return r.fulfill({status:502});
      if(privateResponse==='complete')return r.fulfill({json:{decks:catalog.decks}});
      return r.fulfill({status:401});
    }
    return r.abort();
  });
  await context.addInitScript(n=>{
    window.testNow=n;Date.now=()=>window.testNow;
    window.testAlarms=[];window.testBackup=null;
    window.FlashcardAndroid={isEnabled:()=>true,notificationHour:()=>18,
      setSchedule:(enabled,when,hour)=>window.testAlarms.push([enabled,when,hour]),
      exportBackup:json=>{window.testBackup=JSON.parse(json);}};
    window.testRead=(store,key)=>new Promise((resolve,reject)=>{
      const opening=indexedDB.open('pokemon-move-flashcards',1);
      opening.onerror=()=>reject(opening.error);opening.onsuccess=()=>{
        const db=opening.result,tx=db.transaction(store),req=key===null?tx.objectStore(store).getAll():tx.objectStore(store).get(key);
        tx.oncomplete=()=>db.close();req.onerror=()=>reject(req.error);req.onsuccess=()=>resolve(req.result);
      };
    });
    window.testWrite=(kv,reviews=null)=>new Promise((resolve,reject)=>{
      const opening=indexedDB.open('pokemon-move-flashcards',1);
      opening.onupgradeneeded=()=>{opening.result.createObjectStore('kv');opening.result.createObjectStore('reviews');};
      opening.onerror=()=>reject(opening.error);opening.onsuccess=()=>{
        const db=opening.result,tx=db.transaction(['kv','reviews'],'readwrite');
        for(const [k,v] of Object.entries(kv))tx.objectStore('kv').put(v,k);
        if(reviews){tx.objectStore('reviews').clear();for(const v of reviews)tx.objectStore('reviews').put(v,v.id);}
        tx.oncomplete=()=>{db.close();resolve();};tx.onerror=()=>reject(tx.error);
      };
    });
  },now);
  const page=await context.newPage();page.on('pageerror',e=>errors.push(e.message));
  const wait=needle=>page.waitForFunction(needle);
  const text=(selector,needle)=>page.waitForFunction(([s,n])=>document.querySelector(s)?.textContent.includes(n),[selector,needle]);
  const click=selector=>page.locator(selector).tap({timeout:7000});
  const read=()=>page.evaluate(()=>window.testRead('kv','session'));
  const report=async first=>{await page.locator('#completed').waitFor({state:'visible'});await text('#sessionScore','初回正答率 '+first+'%');};
  const reload=async()=>{await page.reload();await page.locator('#home').waitFor({state:'visible'});};
  const layout=async()=>assert.deepEqual(await page.evaluate(()=>[innerWidth,document.documentElement.scrollWidth]),[width,width]);
  const setNow=n=>page.evaluate(n=>{window.testNow=n;},n);
  const grade=async yes=>{
    const before=(await read()).index;
    await click('#reveal');await page.locator('#answer').waitFor({state:'visible'});
    assert.match(await page.locator('#answer').textContent(),/\d+ → \d+/);
    await click(yes?'#correct':'#again');
    await page.waitForFunction(async n=>(await window.testRead('kv','session'))?.index===n,before+1);
  };
  try {
    const {deck,cards}=fixture(),future=cards.slice(30);
    const seed=Object.values(stored(future,true,now-C.DAY+31000));
    await page.goto(sameOrigin+'/__android_fixture__');
    await page.evaluate(([d,s,c])=>window.testWrite({decks:[d],catalog:c,catalogChecked:Date.now()},s),[deck,seed,stale]);
    await page.goto(sameOrigin+homePath);
    await page.locator('#deck option[value="custom:android-test"]').waitFor({state:'attached'});
    await page.locator('#deck').selectOption(deck.id);
    await click('#edit');
    await page.locator('#search').fill('clefable');
    await page.locator('#results button').first().tap();
    assert.match(await page.locator('#chargedOptions').textContent(),/マジカルフレイム/);
    await click('#cancelEdit');
    await page.locator('#deck').selectOption(deck.id);
    if(await page.locator('#syncPanel').count())await click('#syncPanel summary');
    await click('#sync');await text('#catalogSyncStatus','最新です');
    catalogResponse='stale';
    await click('#sync');await text('#catalogSyncStatus','配信データが端末より古い');
    catalogResponse='offline';
    await click('#sync');await text('#catalogSyncStatus','更新できませんでした');
    catalogResponse='newer';
    await click('#sync');await text('#catalogSyncStatus','更新しました');
    assert.equal(await page.evaluate(async()=> (await window.testRead('kv','catalog')).revision),newer.revision);
    assert.equal(await page.evaluate(async()=> (await window.testRead('kv','decks')).some(d=>d.id==='meta:legacy')),false);
    assert.equal(await page.evaluate(async()=> (await window.testRead('kv','catalog')).decks.some(d=>d.id==='meta:legacy')),false);
    await click('#connect');await text('#privateSyncStatus','接続キーを確認');
    privateResponse='unavailable';await click('#connect');await text('#privateSyncStatus','カスタムメタを同期できません');
    privateResponse='complete';await click('#connect');await text('#privateSyncStatus','カスタムメタを同期しました');
    privateResponse='unauthorized';
    const saved=()=>page.evaluate(async()=>Promise.all([
      window.testRead('kv','catalog'),window.testRead('kv','decks'),window.testRead('reviews',null),
      window.testRead('kv','catalogChecked'),window.testRead('kv','session')
    ]));
    const good=await saved();
    for(const invalid of ['empty','bad-date','bad-pool']){
      catalogResponse=invalid;
      await click('#sync');await text('#catalogSyncStatus','更新できませんでした');
      assert.deepEqual(await saved(),good);
    }
    await page.reload();await page.locator('#deck option[value="custom:android-test"]').waitFor({state:'attached'});
    assert.deepEqual(await saved(),good);
    await page.locator('#deck').selectOption(deck.id);

    assert.deepEqual(await page.evaluate(()=>window.testRead('reviews',null)),JSON.parse(JSON.stringify(seed)).sort((a,b)=>a.id<b.id?-1:a.id>b.id?1:0));
    catalogResponse='same';
    await click('[data-size="30"]');await text('#start','30問');
    await click('#start');await text('#progress','1 / 30');
    const initial=await read();
    assert.equal(initial.cards.length,30);
    const initialKeys=new Set(initial.cards.map(C.key));
    assert.deepEqual(initialKeys,new Set(cards.slice(0,30).map(C.key)));
    await grade(false);
    const original=(await read()).cards[0];await click('#undo');await text('#progress','1 / 30');
    assert.equal(C.key((await read()).cards[0]),C.key(original));
    await click('#again');await page.waitForFunction(async()=> (await window.testRead('kv','session')).index===1);
    // Mid-session process recreation retains the existing DB and the recorded miss.
    await reload();
    const readBeforeQueued=await read();
    if(!await page.locator('#sync').isVisible())await click('#syncPanel summary');
    const catalogGets=requests.filter(s=>s.endsWith('/reader-api/v1/flashcards')).length;
    await click('#sync');await text('#catalogSyncStatus','学習の途中です');
    assert.equal(requests.filter(s=>s.endsWith('/reader-api/v1/flashcards')).length,catalogGets);
    assert.deepEqual(await read(),readBeforeQueued);
    await click('#resume');await text('#progress','2 / 30');
    assert.equal((await read()).grades[0],false);
    for(let i=1;i<30;i++){if(i===29)await setNow(now+31000);await grade(i>=6);}
    await report(80);
    await click('#finishHome');await text('#catalogSyncStatus','最新です');
    assert.equal(requests.filter(s=>s.endsWith('/reader-api/v1/flashcards')).length,catalogGets+1);
    await click('#resume');await report(80);
    const first=await read(),miss=new Set(first.cards.slice(0,6).map(C.key));
    await text('#retryMissed','6問');await text('#next10','8問出題');await text('#next30','8問出題');
    await layout();
    const completedReviews=await page.evaluate(()=>window.testRead('reviews',null));
    await reload();await setNow(now+31000);await click('#resume');await report(80);
    const button=width===320?'#next10':'#next30';
    await click(button);await text('#progress','1 / 8');
    const continued=await read();assert.deepEqual(new Set(continued.cards.slice(0,6).map(C.key)),miss);
    assert.deepEqual(new Set(continued.cards.slice(6).map(C.key)),new Set(future.map(C.key)));
    // Restore only the synthetic fixture to exercise the independent retry action.
    await page.evaluate(([s,r])=>window.testWrite({session:s,undo:null},r),[first,completedReviews]);
    await reload();await setNow(now+31000);await click('#resume');await click('#retryMissed');await text('#progress','1 / 6');
    const repeat=await read();assert.deepEqual(new Set(repeat.cards.map(C.key)),miss);
    for(let i=0;i<6;i++)await grade(i<4);
    await report(80);await text('#retryScore','67%');await text('#retryMissed','2問');
    await click('#retryMissed');await text('#progress','1 / 2');
    for(let i=0;i<2;i++)await grade(true);
    await report(80);assert.ok(await page.locator('#retryMissed').isHidden());
    for(let i=0;i<2;i++) {
      if(i===0)await click(button);else {assert.ok(await page.locator(button).isHidden());break;}
      await text('#progress','1 / 2');await grade(true);await grade(true);await report(100);
    }
    await text('#eligibleCount','おすすめ学習は完了');
    assert.ok(await page.locator('#next10').isHidden()&&await page.locator('#next30').isHidden());
    await layout();
    await click('#completed details summary');await text('#replay','正解済みを含む');
    await click('#replay');await text('#progress',width===320?'1 / 10':'1 / 30');
    assert.ok((await read()).cards.every(c=>cards.some(d=>C.key(c)===C.key(d))));
    assert.ok(await page.evaluate(()=>window.testAlarms.some(([enabled,t,h])=>enabled&&t>0&&h===18)));
    assert.deepEqual(errors,[]);
    assert.ok(requests.every(url=>url.startsWith(sameOrigin+'/')));
    assert.ok(requests.some(url=>url.endsWith('/app-api/flashcards')));
    console.log(width,'APK asset PASS: 30 / misses6 then 2 / next8 / true empty, full shuffle explicit, undo/restart, native reminder, no live network');
  } finally {await context.close();}
}
(async()=>{
  const browser=await chromium.launch({headless:true,executablePath:process.env.STRATEGY_CHROMIUM_PATH});
  try{for(const width of [320,390])await scenario(browser,width);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
