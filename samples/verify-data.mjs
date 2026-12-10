// STEP 2 data verification only. Java application tests belong to STEP 3/4.
// Run from the project root: node samples/verify-data.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const read = name => readFileSync(new URL(name, import.meta.url), 'utf8');
const json = name => JSON.parse(read(name));
const sorted = values => [...values].sort();
const manifest = json('manifest.json');
const context = json(manifest.context);
const unit = json(manifest.yakuCases);
const columns = ['card_id', 'month', 'name', 'card_type', 'points', 'image_path'];
const lines = read('../hanafuda_cards.csv').trim().split(/\r?\n/);
assert.deepEqual(lines.shift().split(','), columns);
const cards = lines.map(line => {
  const values = line.split(',');
  assert.equal(values.length, columns.length);
  return Object.fromEntries(columns.map((column, index) => [column,
    [0, 1, 4].includes(index) ? Number(values[index]) : values[index]]));
});
const ids = Array.from({ length: 48 }, (_, i) => i + 1);
assert.deepEqual(cards.map(card => card.card_id), ids);
const types = { '光札': [5, 20], '種札': [9, 10], '短冊札': [10, 5], 'カス札': [24, 1] };
for (let month = 1; month <= 12; month++) {
  assert.equal(cards.filter(card => card.month === month).length, 4);
}
for (const [type, [count, points]] of Object.entries(types)) {
  const matching = cards.filter(card => card.card_type === type);
  assert.equal(matching.length, count);
  assert.ok(matching.every(card => card.points === points));
}
assert.equal(cards.reduce((sum, card) => sum + card.points, 0), 264);
for (const card of cards) {
  assert.ok(card.name.length > 0);
  assert.equal(card.image_path, `cards/${String(card.card_id).padStart(2, '0')}.png`);
}
const fromDb = db => db.prepare('SELECT * FROM cards ORDER BY card_id').all()
  .map(row => Object.fromEntries(columns.map(column => [column, row[column]])));
const memory = new DatabaseSync(':memory:');
const actual = new DatabaseSync(process.argv[2] ?? fileURLToPath(new URL('../db/hanafuda_cards.db', import.meta.url)), { readOnly: true });
try {
  memory.exec(read('../hanafuda_cards.sql'));
  assert.equal(JSON.stringify(fromDb(memory)), JSON.stringify(cards));
  assert.equal(JSON.stringify(fromDb(actual)), JSON.stringify(cards));
} finally {
  memory.close();
  actual.close();
}
console.log('PASS master: 48 unique cards, 12 months, types, 264 points, CSV = SQL = SQLite');

// Diagnostic labels are fixture metadata, not Java exception names.
function inputIssues(input) {
  const issues = new Set();
  const entries = input.capturedCards ?? [];
  if (entries.length !== 3) issues.add('PLAYER_COUNT');
  const players = entries.map(entry => entry.playerId);
  if (new Set(players).size !== players.length) issues.add('DUPLICATE_PLAYER');
  if (players.some(id => !context.players.some(player => player.playerId === id))) {
    issues.add('UNREGISTERED_PLAYER');
  }
  const seats = players.map(id => context.players.find(player => player.playerId === id)?.seatNo);
  if (JSON.stringify([...seats].sort()) !== '[1,2,3]') issues.add('SEAT_MISMATCH');
  const captured = entries.flatMap(entry => {
    if (!Array.isArray(entry.cardIds)) { issues.add('MISSING_CARD_IDS'); return []; }
    return entry.cardIds;
  });
  if (captured.length !== 48) issues.add('CARD_COUNT');
  if (captured.some(id => !Number.isInteger(id))) issues.add('CARD_ID_TYPE');
  if (captured.some(id => Number.isInteger(id) && !ids.includes(id))) issues.add('UNKNOWN_CARD');
  if (new Set(captured).size !== captured.length) issues.add('DUPLICATE_CARD');
  if (ids.some(id => !captured.includes(id))) issues.add('MISSING_CARD');
  if (!Number.isInteger(input.roundNo) || input.roundNo < 1 || input.roundNo > context.totalRounds) {
    issues.add('ROUND_RANGE');
  }
  assert.equal(input.gameId, context.gameId);
  return sorted(issues);
}

// Check the consistency of authored expectations, without implementing role detection.
function checkExpected(cardIds, expected) {
  assert.equal(expected.cardCount, cardIds.length);
  assert.equal(expected.cardPoints, cardIds.reduce((sum, id) => sum + cards[id - 1].points, 0));
  const roles = expected.establishedYaku;
  assert.equal(new Set(roles).size, roles.length);
  for (const role of roles) assert.ok(Object.hasOwn(unit.rolePoints, role));
  const applied = roles.filter(role =>
    !(role === 'SHIKO' && roles.includes('GOKO')) &&
    !(role === 'OMOTE_SUGAWARA' && (roles.includes('GOKO') || roles.includes('SHIKO'))) &&
    !(role === 'ROKUTAN' && roles.includes('NANATAN')) &&
    !(['HANAMI', 'TSUKIMI'].includes(role) && roles.includes('NOMI')));
  assert.deepEqual(sorted(expected.appliedYaku), sorted(applied));
  assert.equal(expected.yakuPoints, applied.reduce((sum, code) => sum + unit.rolePoints[code], 0));
}

for (const fixture of manifest.validRounds) {
  const input = json(fixture.input);
  assert.deepEqual(inputIssues(input), [], fixture.id);
  const expected = json(fixture.expected);
  assert.equal(expected.gameId, input.gameId);
  assert.equal(expected.roundNo, input.roundNo);
  assert.equal(expected.results.length, 3);
  assert.deepEqual(sorted(expected.results.map(row => row.playerId)), [17, 18, 19]);
  for (const row of expected.results) {
    const entry = input.capturedCards.find(value => value.playerId === row.playerId);
    assert.equal(row.seatNo, context.players.find(value => value.playerId === row.playerId).seatNo);
    checkExpected(entry.cardIds, row);
    const otherPoints = expected.results.filter(other => other.playerId !== row.playerId)
      .reduce((sum, other) => sum + other.yakuPoints, 0);
    assert.equal(row.roundScore, row.cardPoints - 88 + 2 * row.yakuPoints - otherPoints);
  }
  assert.equal(expected.results.reduce((sum, row) => sum + row.cardPoints, 0), expected.cardPointsTotal);
  assert.equal(expected.cardPointsTotal, 264);
  assert.equal(expected.results.reduce((sum, row) => sum + row.roundScore, 0), expected.roundScoreTotal);
  assert.equal(expected.roundScoreTotal, 0);
  const top = Math.max(...expected.results.map(row => row.roundScore));
  assert.deepEqual(expected.highestScorers, expected.results.filter(row => row.roundScore === top)
    .map(({ playerId, seatNo }) => ({ playerId, seatNo })));
}
assert.deepEqual(json('rounds/baseline.expected.json'), json('rounds/reordered.expected.json'));
console.log(`PASS valid round fixtures: ${manifest.validRounds.length}`);

for (const fixture of manifest.invalidRounds) {
  const raw = read(fixture.input);
  if (fixture.id === 'malformed') {
    assert.throws(() => JSON.parse(raw), SyntaxError);
    assert.deepEqual(fixture.expectedIssues, ['JSON_SYNTAX']);
  } else if (fixture.id === 'duplicate-json-key') {
    // Inspect this intentional fixture as text: JSON.parse discards duplicate keys.
    assert.equal([...raw.matchAll(/"gameId"\s*:/g)].length, 2);
    assert.deepEqual(inputIssues(JSON.parse(raw)), []);
    assert.deepEqual(fixture.expectedIssues, ['DUPLICATE_JSON_KEY']);
  } else {
    assert.deepEqual(inputIssues(JSON.parse(raw)), sorted(fixture.expectedIssues), fixture.id);
  }
}
console.log(`PASS invalid round fixtures: ${manifest.invalidRounds.length}`);

assert.equal(Object.keys(unit.rolePoints).length, 16);
assert.equal(new Set(unit.cases.map(row => row.id)).size, unit.cases.length);
for (const fixture of unit.cases) {
  assert.equal(new Set(fixture.cardIds).size, fixture.cardIds.length);
  assert.ok(fixture.cardIds.every(id => ids.includes(id)));
  checkExpected(fixture.cardIds, fixture.expected);
}
for (const role of Object.keys(unit.rolePoints)) {
  assert.ok(unit.cases.some(row => row.targetYaku === role && row.expected.establishedYaku.includes(role)));
  assert.ok(unit.cases.some(row => row.targetYaku === role && !row.expected.establishedYaku.includes(role)));
}
console.log(`PASS role expectation fixtures: ${unit.cases.length} (16 roles, positive and negative)`);
console.log('STEP 2 data verification passed. This script does not run the Java scoring / integration tests.');
