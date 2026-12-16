const test = require('node:test');
const assert = require('node:assert/strict');
const {turns, history, selectGod, games, nextGame} = require('../resources/public/draft.js');

test('Conquest draft alternates bans and continues the snake through pick ten', () => {
  assert.equal(turns.map(t => t.side[0]).join(''), 'OCOCOCOCCOOCCOOC');
  assert.deepEqual(turns.map(t => t.action), [...Array(6).fill('Ban'), ...Array(10).fill('Pick')]);
  assert.equal(selectGod('  '), false);
  assert.ok(selectGod('Jing Wei'));
  for (let i = 1; i < 16; i++) {
    assert.equal(selectGod('jing-wei'), false);
    assert.equal(history.length, i);
    assert.ok(selectGod('God ' + i));
  }
  assert.equal(selectGod('Extra'), false);
  const last = history.pop();
  assert.ok(selectGod(last));
  assert.equal(history.length, 16);
});

test('each tier list god has a distinct portrait in sprite order', () => {
  const {gods, portraits, key} = require('../resources/public/draft.js');
  const sheet = require('node:fs').readFileSync(require.resolve('../resources/public/gods.png'));
  const width = sheet.readUInt32BE(16);
  const height = sheet.readUInt32BE(20);
  assert.equal(width, height);
  assert.equal(width % 10, 0);
  assert.equal(gods.length, 98);
  assert.equal(portraits.size, gods.length);
  gods.forEach(([name], index) => assert.equal(portraits.get(key(name)), index, name));
});

test('fearless groups accumulate independently of the draft and hold ten gods each', () => {
  history.length = 0;
  for (let i = 0; i < 12; i++) {
    const group = [];
    games.push(group);
    for (let j = 0; j < 10; j++) assert.ok(selectGod(`Prior ${i} god ${j}`, group));
    assert.equal(selectGod('Overflow', group), false);
  }
  assert.equal(history.length, 0);
  assert.equal(selectGod('Prior 0 god 0', games[11]), false);
  assert.equal(selectGod('Prior 0 god 0'), false);
  assert.equal(nextGame(), false);
  for (let i = 0; i < 16; i++) assert.ok(selectGod('Current ' + i));
  assert.ok(nextGame());
  assert.equal(history.length, 0);
  assert.equal(games.at(-1).length, 6);
  assert.equal(selectGod('Prior 11 god 9'), false);
  assert.equal(selectGod('Current 5'), false);
  assert.ok(selectGod('Current 6'));
  assert.equal(selectGod('Current 6', games.at(-1)), false);
});

test('fearless queue skips full groups and returns to earlier unfinished games', () => {
  const {nextFearlessGroup} = require('../resources/public/draft.js');
  const groups = [[], Array(10), [], ['Agni']];
  assert.equal(nextFearlessGroup(groups, groups[0]), groups[2]);
  assert.equal(nextFearlessGroup(groups, groups[2]), groups[3]);
  assert.equal(nextFearlessGroup(groups, groups[3]), groups[0]);
  for (const group of groups) group.length = 10;
  assert.equal(nextFearlessGroup(groups, groups[3]), null);
});
