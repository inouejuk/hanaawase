PRAGMA quick_check;
PRAGMA integrity_check;
PRAGMA foreign_key_check;
PRAGMA user_version;
SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name;
SELECT COUNT(*) AS card_count, SUM(points) AS master_points FROM cards;
SELECT month, COUNT(*) AS card_count FROM cards GROUP BY month ORDER BY month;
SELECT COUNT(*) AS player_count FROM players;
SELECT COUNT(*) AS game_count FROM games;
SELECT g.game_id, g.total_rounds, g.status, COUNT(r.round_no) AS confirmed_rounds
FROM games g LEFT JOIN rounds r ON r.game_id=g.game_id GROUP BY g.game_id ORDER BY g.game_id;
SELECT COUNT(*) AS round_count FROM rounds;
SELECT COUNT(*) AS result_count FROM round_results;
SELECT COUNT(*) AS captured_count FROM captured_cards;
SELECT COUNT(*) AS yaku_count FROM round_yaku_results;
SELECT r.game_id, r.round_no,
 (SELECT COUNT(*) FROM round_results x WHERE x.game_id=r.game_id AND x.round_no=r.round_no) AS result_count,
 (SELECT COUNT(*) FROM captured_cards c WHERE c.game_id=r.game_id AND c.round_no=r.round_no) AS captured_count,
 (SELECT SUM(card_points) FROM round_results x WHERE x.game_id=r.game_id AND x.round_no=r.round_no) AS card_points,
 (SELECT SUM(round_score) FROM round_results x WHERE x.game_id=r.game_id AND x.round_no=r.round_no) AS score_total
FROM rounds r ORDER BY r.game_id, r.round_no;
