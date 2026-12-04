// Tests of the pure range functions of map.html: node tests/web/ranges.test.mjs
import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
const html = readFileSync(new URL('../../src/main/resources/web/map.html', import.meta.url), 'utf8');
const code = html.slice(html.indexOf('/*ranges:pure*/'), html.indexOf('/*ranges:end*/'));
const api = new Function(code + '; return {MAX_RANGES, ACTIONS, rectOf, describe, overlaps, overlapPairs, levelOk, rangeIndexAt, cleanRanges};')();
const box = (a, b, c, d) => ({rect: [a, b, c, d]});
assert.deepEqual(api.rectOf([5, 9], [-3, 2]), [-3, 2, 5, 9]);
assert.deepEqual(api.describe([0, 0, 15, 15]), {blocks: '0,0 ～ 15,15', chunks: '0,0 ～ 0,0', size: '16×16', chunkSize: '1×1'});
assert.equal(api.describe([-1, -1, 0, 0]).chunks, '-1,-1 ～ 0,0');
assert.ok(api.overlaps([0, 0, 10, 10], [10, 10, 20, 20]));
assert.ok(!api.overlaps([0, 0, 9, 9], [10, 0, 20, 9]));
assert.deepEqual(api.overlapPairs([box(0, 0, 10, 10), box(5, 5, 20, 20), box(100, 100, 110, 110), box(20, 20, 30, 30)]), [[1, 2], [2, 4]]);
assert.ok(api.levelOk(1) && api.levelOk(250) && !api.levelOk(0) && !api.levelOk(251) && !api.levelOk(64.5) && !api.levelOk('64'));
assert.equal(api.rangeIndexAt([box(0, 0, 10, 10), box(5, 5, 20, 20)], [6, 6]), 1);
assert.equal(api.rangeIndexAt([box(0, 0, 10, 10)], [50, 50]), -1);
// stored data is cleaned: bad boxes dropped, unknown action reset, at most 20
const raw = [{rect: [0, 0, 1, 1], action: 'sea', y: 70}, {rect: [5, 5, 1, 1]}, {rect: 'x'}, null, {rect: [0, 0, 2, 2], action: 'evil', y: 999}];
const clean = api.cleanRanges(raw);
assert.equal(clean.length, 2);
assert.equal(clean[0].action, 'sea');
assert.equal(clean[1].action, 'none');
assert.equal(clean[1].y, 64);
assert.equal(api.cleanRanges(Array.from({length: 30}, () => box(0, 0, 1, 1))).length, 20);
assert.deepEqual(api.cleanRanges('nope'), []);
console.log('ranges: all passed');
