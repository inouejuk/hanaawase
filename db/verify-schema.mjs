// Development verification only; the application remains Java.
// Run with Node.js 22.13+ (node:sqlite): node db/verify-schema.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const expectedTables = [
  'captured_cards', 'cards', 'game_players', 'games',
  'players', 'round_results', 'round_yaku_results', 'rounds',
];
const tableNames = db => db.prepare(
  "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name"
).all().map(row => row.name);
const rows = db => db.prepare('SELECT * FROM cards ORDER BY card_id').all();
const equalData = (actual, expected) => assert.equal(JSON.stringify(actual), JSON.stringify(expected));
// The historical filename contains "migrations"; it is only used to build a fresh version 1 fixture.
const gameSchemaSql = readFileSync(new URL('./migrations/001_add_game_tables.sql', import.meta.url), 'utf8');
const masterSql = readFileSync(new URL('../hanafuda_cards.sql', import.meta.url), 'utf8');
const testNames = [];

function check(name, run) {
  run();
  testNames.push(name);
}

function expectConstraint(db, sql, ...args) {
  assert.throws(() => db.prepare(sql).run(...args), /constraint|FOREIGN KEY|NOT NULL|UNIQUE|CHECK/i);
}

// All fixtures live in memory. No test data is written to the project database.
const db = new DatabaseSync(':memory:');
const actual = new DatabaseSync(process.argv[2] ?? fileURLToPath(new URL('./hanafuda_cards.db', import.meta.url)), { readOnly: true });
try {
  db.exec(masterSql);
  const before = rows(db);
  db.exec(gameSchemaSql);
  check('fresh version 1 initialization preserves all 48 master rows', () => {
    equalData(rows(db), before);
    assert.equal(before.length, 48);
    assert.equal(before.reduce((sum, row) => sum + row.points, 0), 264);
    equalData(tableNames(db), expectedTables);
    assert.equal(db.prepare('PRAGMA user_version').get().user_version, 1);
    assert.equal(db.prepare('PRAGMA foreign_keys').get().foreign_keys, 1);
    assert.equal(db.prepare('PRAGMA table_info(rounds)').all().length, 2);
    const fkCount = expectedTables.reduce((sum, table) => sum + new Set(
      db.prepare(`PRAGMA foreign_key_list(${table})`).all().map(fk => fk.id)
    ).size, 0);
    assert.equal(fkCount, 8);
  });

  check('reapplying initialization is rejected and rolls back safely', () => {
    try {
      assert.throws(() => db.exec(gameSchemaSql), /CHECK constraint/);
    } finally {
      db.exec('ROLLBACK');
    }
    equalData(tableNames(db), expectedTables);
    equalData(rows(db), before);
    assert.equal(db.prepare('PRAGMA user_version').get().user_version, 1);
  });

  db.exec(`
    INSERT INTO players(player_id, player_name) VALUES
      (17,'田中'),(18,'佐藤'),(19,'鈴木'),(20,'高橋'),(21,'田中');
    INSERT INTO games(game_id,total_rounds) VALUES(100,3),(101,3);
    INSERT INTO game_players VALUES
      (100,17,1,'田中'),(100,18,2,'佐藤'),(100,19,3,'鈴木'),(100,20,2,'高橋'),
      (101,17,1,'田中'),(101,18,2,'佐藤'),(101,19,3,'鈴木');
    INSERT INTO rounds VALUES(100,1),(100,2),(100,3),(101,1);
    INSERT INTO round_results VALUES
      (100,1,17,1,88,0,20),(100,1,18,2,88,0,-20),(100,1,19,3,88,0,0),
      (100,2,17,1,88,0,15),(100,2,20,2,88,0,-15),(100,2,19,3,88,0,0),
      (100,3,17,1,88,0,20),(100,3,18,2,88,0,-20),(100,3,19,3,88,0,0),
      (101,1,17,1,88,0,0),(101,1,18,2,88,0,0),(101,1,19,3,88,0,0);
    INSERT INTO captured_cards VALUES(100,1,17,1),(100,1,17,2),(100,2,17,1),(101,1,17,1);
    INSERT INTO round_yaku_results VALUES
      (100,1,17,'HANAMI','花見で一杯',20,1),(100,1,17,'TSUKIMI','月見で一杯',20,0),
      (100,2,17,'HANAMI','花見で一杯',20,1);
  `);
  // Fixture points only exercise DB constraints/aggregation, not game scoring.
  check('substitute and returning player share a seat across different rounds', () => {
    equalData(db.prepare('SELECT player_id FROM round_results WHERE game_id=100 AND seat_no=2 ORDER BY round_no')
      .all().map(row => row.player_id), [18, 20, 18]);
  });
  check('duplicate person and two people in one seat are rejected', () => {
    expectConstraint(db, "INSERT INTO game_players VALUES(100,17,3,'田中')");
    expectConstraint(db, 'INSERT INTO round_results VALUES(100,1,20,2,0,0,0)');
    expectConstraint(db, 'INSERT INTO round_results VALUES(100,1,17,3,0,0,0)');
  });
  check('unregistered person, wrong seat and missing round are rejected', () => {
    expectConstraint(db, 'INSERT INTO round_results VALUES(100,4,17,1,0,0,0)');
    db.exec('INSERT INTO rounds VALUES(100,4)');
    expectConstraint(db, 'INSERT INTO round_results VALUES(100,4,21,1,0,0,0)');
    expectConstraint(db, 'INSERT INTO round_results VALUES(100,4,17,2,0,0,0)');
    db.exec('DELETE FROM rounds WHERE game_id=100 AND round_no=4');
  });
  check('card duplicates, unknown cards and nonparticipants are rejected', () => {
    expectConstraint(db, 'INSERT INTO captured_cards VALUES(100,1,18,1)');
    expectConstraint(db, 'INSERT INTO captured_cards VALUES(100,1,17,49)');
    expectConstraint(db, 'INSERT INTO captured_cards VALUES(100,1,20,3)');
    expectConstraint(db, "INSERT INTO round_yaku_results VALUES(100,1,20,'KUSA','くさ',20,1)");
    expectConstraint(db, "INSERT INTO round_yaku_results VALUES(100,1,17,'HANAMI','花見で一杯',20,1)");
  });
  check('required fields and local value checks are enforced', () => {
    expectConstraint(db, 'INSERT INTO players(player_name) VALUES(NULL)');
    expectConstraint(db, "INSERT INTO players(player_name) VALUES('   ')");
    expectConstraint(db, "INSERT INTO players(player_name,is_active) VALUES('無効',2)");
    expectConstraint(db, 'INSERT INTO games(total_rounds) VALUES(4)');
    expectConstraint(db, "INSERT INTO games(status) VALUES('PAUSED')");
    expectConstraint(db, "INSERT INTO game_players VALUES(100,21,4,'田中')");
    expectConstraint(db, 'INSERT INTO rounds VALUES(100,1.5)');
    expectConstraint(db, 'INSERT INTO rounds VALUES(100,13)');
    expectConstraint(db, 'UPDATE round_results SET card_points=265 WHERE game_id=100 AND round_no=1 AND player_id=17');
    expectConstraint(db, 'UPDATE round_results SET round_score=1.5 WHERE game_id=100 AND round_no=1 AND player_id=17');
    expectConstraint(db, 'UPDATE round_yaku_results SET is_applied=2 WHERE game_id=100 AND round_no=1');
  });
  check('rename and deactivation preserve historical name and scores', () => {
    db.exec("UPDATE players SET player_name='田中太郎',is_active=0 WHERE player_id=17");
    assert.equal(db.prepare('SELECT player_name_at_game FROM game_players WHERE game_id=100 AND player_id=17').get().player_name_at_game, '田中');
    assert.equal(db.prepare('SELECT COUNT(*) n FROM round_results WHERE player_id=17').get().n, 4);
    assert.equal(db.prepare('SELECT COUNT(*) n FROM players WHERE player_id=17 AND is_active=1').get().n, 0);
    expectConstraint(db, 'DELETE FROM players WHERE player_id=17');
    expectConstraint(db, 'DELETE FROM cards WHERE card_id=1');
    expectConstraint(db, 'DELETE FROM game_players WHERE game_id=100 AND player_id=17');
  });
  check('fractional averages, empty participation and no-child rounds are counted correctly', () => {
    const avg = db.prepare('SELECT COUNT(*) n,AVG(round_score) avg FROM round_results WHERE game_id=100 AND player_id=?');
    assert.equal(avg.get(17).avg, 55 / 3);
    assert.equal(avg.get(18).n, 2);
    assert.equal(avg.get(20).avg, -15);
    assert.equal(avg.get(19).n, 3);
    assert.equal(avg.get(19).avg, 0);
    assert.equal(avg.get(21).n, 0);
    assert.equal(avg.get(21).avg, null);
    equalData(db.prepare('SELECT SUM(round_score) score FROM round_results WHERE game_id=100 GROUP BY seat_no ORDER BY seat_no')
      .all().map(row => row.score), [55, -55, 0]);
  });
  check('failed write transaction preserves the prior round', () => {
    db.exec('BEGIN IMMEDIATE');
    try {
      db.exec('DELETE FROM rounds WHERE game_id=100 AND round_no=1');
      db.exec('INSERT INTO rounds VALUES(100,1)');
      assert.throws(() => db.exec('INSERT INTO round_results VALUES(100,1,999,1,0,0,0)'), /FOREIGN KEY/);
    } finally {
      db.exec('ROLLBACK');
    }
    assert.equal(db.prepare('SELECT COUNT(*) n FROM captured_cards WHERE game_id=100 AND round_no=1').get().n, 2);
    assert.equal(db.prepare('SELECT COUNT(*) n FROM round_results WHERE game_id=100 AND round_no=1').get().n, 3);
  });
  check('round deletion cascades and keeps other rounds and games', () => {
    db.exec('DELETE FROM rounds WHERE game_id=100 AND round_no=2');
    for (const table of ['round_results', 'captured_cards', 'round_yaku_results']) {
      assert.equal(db.prepare(`SELECT COUNT(*) n FROM ${table} WHERE game_id=100 AND round_no=2`).get().n, 0);
    }
    equalData(db.prepare('SELECT round_no FROM rounds WHERE game_id=100 ORDER BY round_no').all().map(row => row.round_no), [1, 3]);
    assert.equal(db.prepare('SELECT COUNT(*) n FROM captured_cards WHERE game_id=101').get().n, 1);
    assert.equal(db.prepare('SELECT COUNT(*) n FROM players').get().n, 5);
    assert.equal(db.prepare('SELECT COUNT(*) n FROM cards').get().n, 48);
  });
  check('physical constraints and real database integrity are healthy', () => {
    equalData(db.prepare('PRAGMA foreign_key_check').all(), []);
    assert.equal(db.prepare('PRAGMA integrity_check').get().integrity_check, 'ok');
    equalData(tableNames(actual), expectedTables);
    equalData(rows(actual), before);
    equalData(actual.prepare('PRAGMA foreign_key_check').all(), []);
    assert.equal(actual.prepare('PRAGMA integrity_check').get().integrity_check, 'ok');
    assert.equal(actual.prepare('PRAGMA user_version').get().user_version, 1);
    for (const table of expectedTables) {
      equalData(actual.prepare(`PRAGMA table_info(${table})`).all(), db.prepare(`PRAGMA table_info(${table})`).all());
      equalData(actual.prepare(`PRAGMA foreign_key_list(${table})`).all(), db.prepare(`PRAGMA foreign_key_list(${table})`).all());
      equalData(actual.prepare(`PRAGMA index_list(${table})`).all(), db.prepare(`PRAGMA index_list(${table})`).all());
    }
  });
} finally {
  db.close();
  actual.close();
}

export const result = { passed: testNames.length, tests: testNames };
console.log(JSON.stringify(result, null, 2));
