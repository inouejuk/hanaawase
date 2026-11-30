# 花札得点計算アプリ SQLite物理設計書

| 項目 | 内容 |
|---|---|
| バージョン | 1.0 |
| 更新日 | 2026-11-26 |
| 基準 | [DB論理設計Ver.0.2](db-logical-design_v0.2-pk-fk.md) と利用者が承認した5項目 |
| DDL | [001_add_game_tables.sql](migrations/001_add_game_tables.sql) |
| 実装 | `hanafuda_cards.db`、`PRAGMA user_version=1`、8テーブル・38カラム |
| 検証 | [verify-schema.mjs](verify-schema.mjs) の12項目を実行済み |

## 1. 承認済みの設計判断

`seat_no=1～3` を試合内の得点枠とする。代打は回戦間の交代に限定し、同一回戦の共同担当は扱わない。`players.is_active` で新規選択の候補を制御し、過去の履歴は保持する。`rounds.status` は作らず、回戦行の存在で確定済みを表す。論理設計の複合PK・UQ・8本のFKを採用する。

## 2. テーブルと型

| テーブル | カラムと型 | PK |
|---|---|---|
| cards | card_id INTEGER、month INTEGER、name TEXT、card_type TEXT、points INTEGER、image_path TEXT | card_id |
| players | player_id INTEGER、player_name TEXT、created_at TEXT、is_active INTEGER | player_id |
| games | game_id INTEGER、total_rounds INTEGER、status TEXT、started_at TEXT | game_id |
| game_players | game_id INTEGER、player_id INTEGER、seat_no INTEGER、player_name_at_game TEXT | game_id・player_id |
| rounds | game_id INTEGER、round_no INTEGER | game_id・round_no |
| round_results | game_id INTEGER、round_no INTEGER、player_id INTEGER、seat_no INTEGER、card_points INTEGER、yaku_points INTEGER、round_score INTEGER | game_id・round_no・player_id |
| captured_cards | game_id INTEGER、round_no INTEGER、player_id INTEGER、card_id INTEGER | game_id・round_no・card_id |
| round_yaku_results | game_id INTEGER、round_no INTEGER、player_id INTEGER、yaku_code TEXT、yaku_name TEXT、yaku_points INTEGER、is_applied INTEGER | game_id・round_no・player_id・yaku_code |

新規7テーブルの必須値はNOT NULLとする。`players.player_id` と `games.game_id` はSQLiteのINTEGER PRIMARY KEYによる自動採番を用いる。登録済みIDは通常操作で変更しない。cardsの6カラム・48行は元の定義のまま保持した。

登録・開始日時はTEXTのUTC日時を `YYYY-MM-DDTHH:MM:SS.SSSZ` 形式で自動設定する。表示時に日本時間等へ変換する。Java側も同じ形式を使い、並び順とタイムゾーンをそろえる。

## 3. 一意制約とCHECK

| 対象 | 制約 |
|---|---|
| game_players | `UNIQUE(game_id,player_id,seat_no)`。3列FKの参照先として設ける |
| round_results | `UNIQUE(game_id,round_no,seat_no)`。同一回戦の同じ枠に2人を登録できない |
| 名前 | 前後のASCII空白を除いた長さ1～255をCHECK。Unicodeを含む空白処理・保存前の正規化はJavaで行う。同名は許可 |
| is_active・is_applied | 0または1 |
| total_rounds | 3・6・9・12、初期12 |
| games.status | IN_PROGRESSまたはCOMPLETED、初期IN_PROGRESS |
| seat_no | 1・2・3 |
| round_no | 整数で1～12。試合のtotal_rounds以内であることはJavaで検証 |
| card_points | 整数で0～264 |
| round_results.yaku_points | 0以上の整数 |
| round_score | 整数、負数も可 |
| 成立役 | コード・名前は空白のみ不可。所定点は20・30・40・60・200。16役のコード・名前・点数の対応と成立条件はJavaで検証 |

`UNIQUE(game_id,seat_no)` をgame_playersには付けない。同じ枠の歴代担当者が複数人いることを許容する。NULLで複合キー・FKを回避できないよう、複合キーの構成列も明示的にNOT NULLとする。

## 4. 外部キーと削除動作

全接続でトランザクション開始前に `PRAGMA foreign_keys=ON` を設定し、値が1であることを確認する。この設定はDBファイルに恒久保存されない。

| 子から親へのFK | ON DELETE | 理由 |
|---|---|---|
| game_players.game_id → games.game_id | RESTRICT | 試合全体の削除は現在の機能に含めない |
| game_players.player_id → players.player_id | RESTRICT | 人物を消して履歴を失わず、無効化を用いる |
| rounds.game_id → games.game_id | RESTRICT | 試合全体の誤削除を防ぐ |
| round_results.(game_id,round_no) → rounds | CASCADE | 回戦削除で結果を一括削除する |
| round_results.(game_id,player_id,seat_no) → game_players | RESTRICT | 所属枠の食い違いと出場履歴の誤削除を防ぐ |
| captured_cards.card_id → cards.card_id | RESTRICT | 取得履歴がある札を削除しない |
| captured_cards.(game_id,round_no,player_id) → round_results | CASCADE | 回戦結果に従属する取り札を削除する |
| round_yaku_results.(game_id,round_no,player_id) → round_results | CASCADE | 回戦結果に従属する成立役を削除する |

ON UPDATEは全FKでRESTRICT。通常の改名はキー列を変更せず、players.player_nameのみ更新する。固定表示名の保持、無効プレイヤーの新規参加拒否はJavaの操作契約であり、自由なSQL更新を禁止するトリガーは設けない。

## 5. ER図と正規化の確認

```mermaid
erDiagram
    players ||--o{ game_players : player_id
    games ||--o{ game_players : game_id
    games ||--o{ rounds : game_id
    game_players ||--o{ round_results : game_player_seat
    rounds ||--o{ round_results : game_round
    round_results ||--o{ captured_cards : game_round_player
    cards ||--o{ captured_cards : card_id
    round_results ||--o{ round_yaku_results : game_round_player
```

ER図はキーによる関連を表す。正常な確定回戦では結果3件・取り札48件となるが、FK単独ではこの必須件数を保証しない。

人物、試合参加、回戦、取り札、得点、役明細の単位を分け、札名等を取り札へ複製しない。次の重複は目的を明示して維持するため、全項目が厳密な第三正規形であるとは扱わない。

- cardsの種別と札点：既存マスタの契約を維持し、CHECKで対応を守る。
- game_playersの固定名：現在名とは別の、試合参加登録時点の履歴。
- round_resultsのseat_no：所属情報と重複するが、枠の重複禁止と3列FKを実現するために必要。
- 札点・役点・回戦得点：確定時の計算結果を保存する仕様。取り札・役内訳から検算する。
- 成立役の名前・所定役点：判定時の内訳を保存する。役定義との一致をJavaで検証する。

## 6. インデックス

PK・UNIQUEのインデックスに加え、プレイヤーの参加履歴、試合の日時順、個人成績、所属者の参照確認、取り札の担当者別取得、札マスタの参照確認、個人の役履歴に対応する7本を追加する。DDLの `idx_` で始まる定義を参照する。小規模なデータを前提に、未計測の性能値や追加の集計キャッシュは設けない。

## 7. 移行と保存操作

現在のDBは移行済みでuser_version=1。移行前のcardsのみのDBを [バックアップ](backups/hanafuda_cards_before_001.db) に保持する。移行SQLは一度だけ適用し、既存cardsを削除・再作成しない。

新しいDBを作る場合は、空のDBへルートの [札マスタSQL](../hanafuda_cards.sql) を適用後、user_version=0・cardsの6カラム48件を確認して001を適用する。移行SQLも一時テーブルのCHECKでこの版・列数・枚数・264点を確認する。SQL全体をトランザクションで実行し、途中失敗時は必ずROLLBACKする。user_version=1への再適用は拒否する。Javaの接続・移行ランナーは後続の実装対象。

回戦確定は `rounds → round_results → captured_cards/round_yaku_results` の順。回戦削除はroundsを削除すると子行へCASCADEする。修正は該当回戦の子行・結果を入れ替える。いずれも検証、データ更新、games.status更新を同一トランザクションで行う。

次はJava側で、3人・3枠・全48枚、個人別の札点・役点・得点式、総和0、最小欠番、予定回戦数、マスタ名変更・無効化の運用を実装する。DBに行を直接追加しただけでは、回戦の完全性や試合状態は自動更新されない。

## 8. 検証方法と結果

Node.js 22.13以降の組み込み `node:sqlite` を使い、プロジェクト直下で `node db/verify-schema.mjs` を実行する。Nodeは開発時の検証だけに使用し、アプリの実装言語はJavaのまま。

2026-11-26に12項目すべて成功。移行、再適用の拒否、札マスタ保持、8本のFK、代打と復帰、同枠・同人・札の重複拒否、参照先不正、値制約、名前履歴・無効化、小数平均、失敗時ロールバック、回戦削除のCASCADEを確認した。実DBは読み取り専用で健全性と定義を確認し、テスト用データはメモリ上だけに作成した。

検証データの一部の点数はDB制約・集計専用の仮数値であり、Javaの役判定・得点計算のテストを兼ねない。ゲームルールの具体的な札IDと期待得点を用いたJUnit、およびJSONからの通しテストは未実装。
