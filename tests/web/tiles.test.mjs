// Tests of the pure tile functions of map.html: node tests/web/tiles.test.mjs
import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
const html = readFileSync(new URL('../../src/main/resources/web/map.html', import.meta.url), 'utf8');
const code = html.slice(html.indexOf('/*tiles:pure*/'), html.indexOf('/*tiles:end*/'));
const {tileState, applyStamps, expire} = new Function(code + '; return {tileState, applyStamps, expire};')();
const L = 60000, now = 1_000_000;
// never loaded: new, whatever the age rules
assert.equal(tileState({at: 0}, now, L), 'new');
// loaded and good
assert.equal(tileState({at: now - 1000, image: {}}, now, L), '');
// loaded and old: only checked, never fetched blindly
assert.equal(tileState({at: now - L - 1, image: {}}, now, L), 'stale');
// marked as changed: fetched again like a new one
assert.equal(tileState({at: now - 10, need: true}, now, L), 'new');
// busy or waiting to retry: left alone
assert.equal(tileState({at: 0, busy: true}, now, L), '');
assert.equal(tileState({at: 0, need: true, retry: now + 5000}, now, L), '');
assert.equal(tileState({at: 0, need: true, retry: now - 1}, now, L), 'new');
// stamps: same renews, different marks, missing answer leaves as it is
const same = {stamp: 'a'}, diff = {stamp: 'a'}, none = {stamp: null}, absent = {stamp: 'z', at: 5};
const changed = applyStamps([{r: same, rx: 0, rz: 0}, {r: diff, rx: 1, rz: 0}, {r: none, rx: 2, rz: 0}, {r: absent, rx: 3, rz: 0}], {'0,0': 'a', '1,0': 'b', '2,0': ''}, 777);
assert.equal(changed, 1);
assert.equal(same.at, 777); assert.ok(!same.need);
assert.equal(diff.need, true);
assert.equal(none.at, 777);      // a region without a file held no stamp and still has none
assert.equal(absent.at, 5);
// the order that matters: a held, old picture never outranks one never seen
const regions = [{at: now - L - 1, image: {}}, {at: 0}, {at: now - 5, image: {}}];
assert.deepEqual(regions.map(r => tileState(r, now, L)), ['stale', 'new', '']);
const r = {at: 500, image: {}}; expire(r); assert.equal(r.at, 1);
const e = {at: 500, image: null}; expire(e); assert.equal(e.at, 0);
console.log('tiles: all passed');
