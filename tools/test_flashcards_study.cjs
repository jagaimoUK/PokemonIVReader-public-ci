'use strict';
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const {runInNewContext, Script} = require('node:vm');
const {createHash} = require('node:crypto');
const asset = readFileSync(join(__dirname, '../app/src/main/assets/flashcards.html'), 'utf8');
const scripts = [...asset.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(match => match[1]);
assert.equal(scripts.length, 5);
// Bundled copies must match the independently tested Web sync sources byte for byte.
const gitBlob = source => createHash('sha1').update('blob '+Buffer.byteLength(source)+'\0').update(source).digest('hex');
assert.equal(gitBlob(scripts[2]), '301fa64b3615cdfd8fd8cadb22847b8039d0a6e8');
assert.equal(gitBlob(scripts[3]), 'ac08ae49196004e1a20d8fcc8efd7ca8c1ecac02');
for (const source of scripts) new Script(source);
const context = {module: {exports: {}}};
runInNewContext(scripts[1], context);
const C = context.module.exports;
const catalog = JSON.parse(scripts[0].split('window.FLASHCARD_BOOTSTRAP=')[1].slice(0, -1));
const plain = value => JSON.parse(JSON.stringify(value));

function fixture(size = 32) {
  const source = catalog.leagues[0].rows.map(({species, fast, charged}) => ({species, fast: fast.slice(0, 1), charged: charged.slice(0, 1)}));
  const unique = C.deckCards({id:'fixture', source:'custom',rows:source,extra:[],excluded:[]},catalog).items
    .slice(0,size).map(c=>({species:c.species,fast:[c.fast],charged:[c.charged]}));
  const deck = {id: 'custom:android-test', name: '合成 Android', source: 'custom', rows: unique, extra: [], excluded: []};
  const cards = C.deckCards(deck, catalog).items;
  assert.equal(cards.length, size);
  return {deck, cards};
}
const keys = xs => plain(xs.map(C.key));
const now = 1_800_000_000_000;
function state(card, correct, at = now) {
  return C.review(C.stateFor(card, null, catalog.moves), correct, at);
}
function stored(cards, correct, at) {
  return Object.fromEntries(cards.map(card => [C.key(card), state(card, correct, at)]));
}
function plan(cards, reviews, at = now, previousSession = null) {
  return C.planStudy(cards, reviews, catalog.moves, at, {previousSession});
}
const {cards} = fixture();
const misses = cards.slice(0, 6), due = cards.slice(6, 8), early = cards.slice(8, 30), unseen = cards.slice(30);
const reviews = {...stored(misses, false, now), ...stored(due, true, now-C.DAY), ...stored(early, true, now)};
const selected = plan(cards, reviews);
assert.deepEqual(plain(selected.counts), {missed:6, learning:2, due:0, new:2});
assert.deepEqual(new Set(keys(selected.cards.slice(0, 6))), new Set(keys(misses)));
assert.deepEqual(new Set(keys(selected.cards.slice(6, 8))), new Set(keys(due)));
assert.deepEqual(new Set(keys(selected.cards.slice(8))), new Set(keys(unseen)));
for (const cap of [10,30]) {
  const list = C.select([...cards.slice(0, 30), ...misses], reviews, catalog.moves, cap, now);
  assert.equal(list.length, 8); assert.equal(new Set(keys(list)).size, 8);
  assert.deepEqual(new Set(keys(list)), new Set(keys([...misses,...due])));
  const manyMisses = C.select(cards, stored(cards, false, now), catalog.moves, cap, now);
  assert.equal(manyMisses.length, cap);
}
assert.throws(() => C.select(cards, reviews, catalog.moves, 50, now), /10・30/);
const next = stored([cards[0]], true, now);
assert.equal(plan(cards.slice(0,1), next, now+C.DAY-1).cards.length, 0);
assert.equal(plan(cards.slice(0,1), next, now+C.DAY).cards.length, 1);
assert.equal(plan(cards.slice(0,1), next, now+C.DAY+1).cards.length, 1);
assert.equal(C.review(next[C.key(cards[0])], true, now+1).due, now+C.DAY);
const reset = state(cards[0], false);
assert.equal(C.review(reset, true, now+1).due, now+1+C.DAY);
const firstSession = {deck:'x', cards:cards.slice(0,30), index:30, grades:[...Array(6).fill(false),...Array(24).fill(true)]};
assert.equal(C.sessionResult(firstSession).percent,80);
assert.equal(C.sessionResult(firstSession).missed.length,6);
assert.equal(C.retryMissed(firstSession,cards,reviews,catalog.moves,now).cards.length,6);
const corrected = {...reviews,...stored(misses.slice(2),true,now+1)};
const retry = {deck:'x', cards:misses, index:6, grades:[false,false,true,true,true,true]};
assert.deepEqual(new Set(keys(C.retryMissed(retry,cards,corrected,catalog.moves,now+1).cards)),new Set(keys(misses.slice(0,2))));
assert.equal(C.retryMissed(retry,early,corrected,catalog.moves,now+1).cards.length,0);
const single={deck:'x',cards:[cards[0]],index:1,grades:[false]};
assert.equal(C.retryMissed(single,cards,reviews,catalog.moves,now).waitUntil,now+600000);
assert.equal(C.retryMissed(single,cards,reviews,catalog.moves,now+600000).cards.length,1);
assert.equal(C.sessionResult({cards:cards.slice(0,2),index:2}).percent,null);
assert.deepEqual(plain(C.gradeSession({cards:cards.slice(0,2),index:1},true).grades),[null,true]);
const shuffled=C.shuffle(cards,()=>0.12);
assert.deepEqual(new Set(keys(shuffled)),new Set(keys(cards)));
assert.notDeepEqual(keys(shuffled),keys(cards));
assert.deepEqual(plain(C.counts(9,35,4)),[4,4,4,4]); // Existing energy calculation.
assert.equal(asset.includes('data-size="50"'),false);
for (const id of ['homeReplay','retryMissed','next10','next30']) assert.ok(asset.includes('id="'+id+'"'));
console.log('APK bundled flashcards: priority, 8 not capped placeholders, due boundary, six-to-two, cooldown, legacy scores, IDs and answer regression PASS');
module.exports = {asset, catalog, C, fixture, stored, now};
