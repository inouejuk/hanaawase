-- Fresh database preparation only. Apply once to the new, unpublished cards-only
-- database (internal user_version = 0) to produce the version 1 eight-table schema.
-- Never apply this script to an existing user's database or during a JAR update.
-- The caller must roll back if any statement fails.
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;

CREATE TEMP TABLE migration_001_guard (
    source_version INTEGER NOT NULL CHECK(source_version = 0),
    master_columns INTEGER NOT NULL CHECK(master_columns = 6),
    master_count INTEGER NOT NULL CHECK(master_count = 48),
    master_points INTEGER NOT NULL CHECK(master_points = 264)
);
INSERT INTO migration_001_guard
SELECT (SELECT user_version FROM pragma_user_version),
       (SELECT COUNT(*) FROM pragma_table_info('cards')),
       COUNT(*), SUM(points)
FROM cards;
DROP TABLE migration_001_guard;

CREATE TABLE players (
    player_id INTEGER PRIMARY KEY,
    player_name TEXT NOT NULL CHECK(length(trim(player_name)) BETWEEN 1 AND 255),
    created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
    is_active INTEGER NOT NULL DEFAULT 1 CHECK(is_active IN (0, 1))
);

CREATE TABLE games (
    game_id INTEGER PRIMARY KEY,
    total_rounds INTEGER NOT NULL DEFAULT 12 CHECK(total_rounds IN (3, 6, 9, 12)),
    status TEXT NOT NULL DEFAULT 'IN_PROGRESS' CHECK(status IN ('IN_PROGRESS', 'COMPLETED')),
    started_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);

CREATE TABLE game_players (
    game_id INTEGER NOT NULL,
    player_id INTEGER NOT NULL,
    seat_no INTEGER NOT NULL CHECK(seat_no IN (1, 2, 3)),
    player_name_at_game TEXT NOT NULL CHECK(length(trim(player_name_at_game)) BETWEEN 1 AND 255),
    PRIMARY KEY (game_id, player_id),
    UNIQUE (game_id, player_id, seat_no),
    FOREIGN KEY (game_id) REFERENCES games (game_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (player_id) REFERENCES players (player_id) ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE TABLE rounds (
    game_id INTEGER NOT NULL,
    round_no INTEGER NOT NULL CHECK(typeof(round_no) = 'integer' AND round_no BETWEEN 1 AND 12),
    PRIMARY KEY (game_id, round_no),
    FOREIGN KEY (game_id) REFERENCES games (game_id) ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE TABLE round_results (
    game_id INTEGER NOT NULL,
    round_no INTEGER NOT NULL,
    player_id INTEGER NOT NULL,
    seat_no INTEGER NOT NULL CHECK(seat_no IN (1, 2, 3)),
    card_points INTEGER NOT NULL CHECK(typeof(card_points) = 'integer' AND card_points BETWEEN 0 AND 264),
    yaku_points INTEGER NOT NULL CHECK(typeof(yaku_points) = 'integer' AND yaku_points >= 0),
    round_score INTEGER NOT NULL CHECK(typeof(round_score) = 'integer'),
    PRIMARY KEY (game_id, round_no, player_id),
    UNIQUE (game_id, round_no, seat_no),
    FOREIGN KEY (game_id, round_no) REFERENCES rounds (game_id, round_no)
        ON UPDATE RESTRICT ON DELETE CASCADE,
    FOREIGN KEY (game_id, player_id, seat_no) REFERENCES game_players (game_id, player_id, seat_no)
        ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE TABLE captured_cards (
    game_id INTEGER NOT NULL,
    round_no INTEGER NOT NULL,
    player_id INTEGER NOT NULL,
    card_id INTEGER NOT NULL,
    PRIMARY KEY (game_id, round_no, card_id),
    FOREIGN KEY (card_id) REFERENCES cards (card_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    FOREIGN KEY (game_id, round_no, player_id) REFERENCES round_results (game_id, round_no, player_id)
        ON UPDATE RESTRICT ON DELETE CASCADE
);

CREATE TABLE round_yaku_results (
    game_id INTEGER NOT NULL,
    round_no INTEGER NOT NULL,
    player_id INTEGER NOT NULL,
    yaku_code TEXT NOT NULL CHECK(length(trim(yaku_code)) > 0),
    yaku_name TEXT NOT NULL CHECK(length(trim(yaku_name)) > 0),
    yaku_points INTEGER NOT NULL CHECK(yaku_points IN (20, 30, 40, 60, 200)),
    is_applied INTEGER NOT NULL CHECK(is_applied IN (0, 1)),
    PRIMARY KEY (game_id, round_no, player_id, yaku_code),
    FOREIGN KEY (game_id, round_no, player_id) REFERENCES round_results (game_id, round_no, player_id)
        ON UPDATE RESTRICT ON DELETE CASCADE
);

CREATE INDEX idx_game_players_player ON game_players (player_id);
CREATE INDEX idx_games_started ON games (started_at DESC, game_id DESC);
CREATE INDEX idx_round_results_player ON round_results (player_id, game_id, round_no);
CREATE INDEX idx_round_results_membership ON round_results (game_id, player_id, seat_no);
CREATE INDEX idx_captured_cards_result ON captured_cards (game_id, round_no, player_id);
CREATE INDEX idx_captured_cards_card ON captured_cards (card_id);
CREATE INDEX idx_round_yaku_results_player ON round_yaku_results (player_id, yaku_code, game_id, round_no);

PRAGMA user_version = 1;
COMMIT;
