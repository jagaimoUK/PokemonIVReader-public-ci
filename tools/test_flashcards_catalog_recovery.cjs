'use strict';
const assert=require('node:assert/strict'), fs=require('node:fs'), {test}=require('node:test');
const filename=process.env.CATALOG_ASSET||require('node:path').join(__dirname,'../app/src/main/assets/flashcards.html');
const src=fs.readFileSync(filename,'utf8');
const bundle=JSON.parse(src.match(/window\.FLASHCARD_BOOTSTRAP=(\{.*?\});<\/script>/s)[1]);
const web=process.env.WEB_CATALOG_PATH?JSON.parse(fs.readFileSync(process.env.WEB_CATALOG_PATH,'utf8')):{...structuredClone(bundle),revision:'b'.repeat(64)};
const core=src.split('<script>')[2].split('</script>')[0];
const C=new Function('module',core+'\nreturn module.exports;')({exports:{}});
const impl=src.slice(src.indexOf('function setCatalogStatus('),src.indexOf('function validateBackup('));
const saved={id:'custom:test',name:'合成確認',source:'custom',rows:[{species:'clefable',fast:['FAIRY_WIND'],charged:['MYSTICAL_FIRE']}],extra:[],excluded:[]};
const clone=x=>JSON.parse(JSON.stringify(x));
async function run(payload,httpStatus=200,previous=bundle,active=null,init=false){
 const runner=new Function('C','window','previous','saved','payload','httpStatus','active','init',`return (async()=>{
 let catalog=previous,decks=[saved],session=active,busy=false,syncing=false,manualCatalogRunning=false,manualCatalogPending=false,privateConnecting=true,updated=17;
 let catalogRecoverySource=null,recoveryAttempted=false;const writes=[],requests=[],cell={textContent:''};const $=id=>id==='home'?{hidden:false}:cell;
 const read=async()=>0; const fetch=async(path,options)=>{requests.push(options.headers);return {ok:httpStatus===200,status:httpStatus,json:async()=>payload};};
 const AbortSignal={timeout:()=>null};const transaction=async(_,cb)=>cb({});const put=(tx,k,v)=>writes.push(k);const home=()=>{};const message=()=>{};
 
 ${impl}
 if(init){const chosen=chooseStartupCatalog(previous,window.FLASHCARD_BOOTSTRAP,decks,session);catalog=chosen.catalog;catalogRecoverySource=chosen.recovery;}const before=C.deckCards(saved,catalog).items.length;
 await sync(true);return {status:cell.textContent,writes,requests,before,after:C.deckCards(saved,catalog).items.length,revision:catalog.revision,count:Object.keys(catalog.species).length,unavailable:catalog.leagues[0].unavailable,held:!!catalogRecoverySource};})();`);
 return runner(C,{FLASHCARD_BOOTSTRAP:bundle},clone(previous),clone(saved),payload,httpStatus,active,init);
}
function fresh(){const x=clone(web);x.timestamp='2026-12-24 05:00:00';x.retrieved='2026-12-24';x.revision='a'.repeat(64);return x;}
function unchanged(r,msg){assert.deepEqual(r.writes,[]);assert.equal(r.revision,bundle.revision);assert.equal(r.before,1);assert.equal(r.after,1);assert.match(r.status,msg);}
test('full matching-source snapshot accepted, custom Clefable still playable',async()=>{const r=await run(web);assert.ok(r.writes.includes('catalog'));assert.equal(r.revision,web.revision);assert.equal(r.count,1753);assert.equal(r.after,1);});
test('new upstream addition accepted with previously known coverage',async()=>{const p=fresh();p.sources.sha256['gamemaster.json']='d'.repeat(64);p.species.synthetic_new=clone(p.species.clefable);const r=await run(p);assert.ok(r.writes.includes('catalog'));assert.equal(r.count,1754);assert.equal(r.after,1);});
test('single missing unreferenced species rejected despite >99% coverage',async()=>{const p=fresh(),used=new Set([...p.leagues.flatMap(l=>l.rows),...p.decks.flatMap(d=>d.rows)].map(r=>r.species));const missing=Object.keys(p.species).find(id=>!used.has(id)&&id!=='clefable');assert.ok(missing);delete p.species[missing];p.sources.sha256['gamemaster.json']='b'.repeat(64);unchanged(await run(p),/収録範囲を確認できません/);});
test('one row omitted while claiming unchanged ranking source rejected',async()=>{const p=fresh();p.leagues[0].rows.pop();unchanged(await run(p),/収録範囲を確認できません/);});
test('changed source removes a previously legal move: preserve and request reconciliation',async()=>{const p=fresh();p.sources.sha256['gamemaster.json']='c'.repeat(64);p.species.clefable.charged=p.species.clefable.charged.filter(x=>x!=='MYSTICAL_FIRE');unchanged(await run(p),/収録範囲に変更があります/);});
test('invalid or missing source manifest rejected',async()=>{const p=fresh();p.sources.sha256['gamemaster.json']='bad';unchanged(await run(p),/収録範囲を確認できません/);});
test('stale source keeps catalog and does not advance check stamp',async()=>{const p=fresh();p.timestamp='2026-12-05 05:00:00';p.retrieved='2026-12-05';const r=await run(p);assert.equal(r.revision,bundle.revision);assert.ok(!r.writes.includes('catalogChecked'));assert.match(r.status,/古いため/);});
test('204 and 304 preserve catalog with check stamp',async()=>{for(const status of [204,304]){const r=await run(null,status);assert.equal(r.revision,bundle.revision);assert.deepEqual(r.writes,['catalogChecked','updated']);assert.equal(r.after,1);}});
test('502 preserves all prior state',async()=>unchanged(await run(null,502),/更新できませんでした/));
test('recover from a previously incomplete cached species set using full current data',async()=>{const p=clone(bundle);p.species={clefable:p.species.clefable};p.timestamp='2026-12-19 12:00:00';p.revision='f'.repeat(64);const r=await run(fresh(),200,p);assert.ok(r.writes.includes('catalog'));assert.equal(r.count,1753);assert.equal(r.after,1);});
test('active session defers manual refresh, no transaction',async()=>{const active={index:0,cards:[{species:'clefable',fast:'FAIRY_WIND',charged:'MYSTICAL_FIRE'}]};const r=await run(fresh(),200,bundle,active);unchanged(r,/学習の途中/);});

function corruptFuture(){const p=clone(bundle);p.species={clefable:p.species.clefable};p.timestamp='2026-12-31 12:00:00';p.revision=web.revision;return p;}
test('future-stamped corrupt cache with same real Web revision: unconditional real-current full repair',async()=>{const r=await run(web,200,corruptFuture(),null,true);assert.equal(r.held,false);assert.deepEqual(r.requests,[{}]);assert.ok(r.writes.includes('catalogRecoveryOriginal'));assert.ok(r.writes.includes('catalog'));assert.equal(r.count,1753);assert.equal(r.revision,web.revision);assert.equal(r.after,1);assert.match(r.status,/復旧しました/);});
test('204/304 after known-corrupt startup uses bundled data without declaring repair or writing',async()=>{for(const code of [204,304]){const r=await run(null,code,corruptFuture(),null,true);assert.equal(r.held,true);assert.deepEqual(r.requests,[{}]);assert.deepEqual(r.writes,[]);assert.equal(r.count,1753);assert.match(r.status,/内蔵版/);}});
test('502 after known-corrupt startup keeps evidence and bundled playable',async()=>{const r=await run(null,502,corruptFuture(),null,true);assert.equal(r.held,true);assert.deepEqual(r.writes,[]);assert.equal(r.after,1);assert.match(r.status,/照合に失敗/);});
test('unknown card in interrupted session permits recovery only with fully renderable new snapshot',async()=>{const active={index:0,cards:[{species:'synthetic_new',fast:'FAIRY_WIND',charged:'MYSTICAL_FIRE'}]};const refused=await run(web,200,corruptFuture(),active,true);assert.equal(refused.held,true);assert.deepEqual(refused.writes,[]);assert.match(refused.status,/途中の学習/);const p=fresh();p.sources.sha256['gamemaster.json']='d'.repeat(64);p.species.synthetic_new=clone(p.species.clefable);const restored=await run(p,200,corruptFuture(),active,true);assert.equal(restored.held,false);assert.ok(restored.writes.includes('catalog'));assert.ok(!restored.writes.includes('session'));});
test('new rank hash cannot pad a partial list with duplicate species',async()=>{const p=fresh();p.sources.sha256['rankings-1500.json']='f'.repeat(64);p.leagues[0].rows[10]=clone(p.leagues[0].rows[0]);unchanged(await run(p),/更新できませんでした/);});
test('valid cached current snapshot is not treated as corrupt',async()=>{const r=await run(null,304,web,null,true);assert.equal(r.held,false);assert.deepEqual(r.requests,[{'If-None-Match':'"'+web.revision+'"'}]);assert.deepEqual(r.writes,['catalogChecked','updated']);});


for(const section of ['ranking','preset']) test('reject '+section+' globally known but species-illegal move before any write',async()=>{
 const p=fresh();
 const row=section==='ranking'?p.leagues[0].rows[0]:p.decks.find(d=>d.id.startsWith('meta:pvpoke:')).rows[0];
 const illegal=Object.keys(p.moves).find(id=>p.moves[id].cost>0&&!p.species[row.species].charged.includes(id));
 assert.ok(illegal);row.charged=[illegal];assert.equal(C.cards([row],p).invalid,1);
 p.sources.sha256['rankings-1500.json']='f'.repeat(64);
 unchanged(await run(p),/更新できませんでした/);
});

test('equal claimed revision but illegal row must not mark catalog as checked',async()=>{
 const p=fresh();p.revision=bundle.revision;p.sources.sha256['rankings-1500.json']='f'.repeat(64);
 const row=p.leagues[0].rows[0];
 row.charged=[Object.keys(p.moves).find(id=>p.moves[id].cost>0&&!p.species[row.species].charged.includes(id))];
 assert.equal(C.cards([row],p).invalid,1);unchanged(await run(p),/更新できませんでした/);
});
test('legal single charged row under new source and explicit unavailable unchanged still accepted',async()=>{
 const p=fresh(),l=p.leagues[0],row=l.rows[0];
 l.rows[0]={...row,charged:row.charged.slice(0,1)};p.sources.sha256['rankings-1500.json']='f'.repeat(64);
 assert.equal(C.cards([l.rows[0]],p).invalid,0);
 const r=await run(p);assert.ok(r.writes.includes('catalog'));assert.equal(r.after,1);
 assert.ok(Array.isArray(web.leagues[0].unavailable)&&web.leagues[0].unavailable.length>0);assert.deepEqual(r.unavailable,web.leagues[0].unavailable);
});
test('startup cache with globally known species-illegal preset row recovers from full current catalog',async()=>{
 const p=fresh(),row=p.decks.find(d=>d.id.startsWith('meta:pvpoke:')).rows[0];
 row.charged=[Object.keys(p.moves).find(id=>p.moves[id].cost>0&&!p.species[row.species].charged.includes(id))];
 assert.equal(C.cards([row],p).invalid,1);p.revision=web.revision;
 const r=await run(web,200,p,null,true);
 assert.equal(r.held,false);assert.deepEqual(r.requests,[{}]);
 assert.ok(r.writes.includes('catalogRecoveryOriginal'));assert.ok(r.writes.includes('catalog'));assert.match(r.status,/復旧しました/);
});
