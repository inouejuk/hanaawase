# 花札得点計算アプリ DB設計

| 項目 | 内容 |
|---|---|
| 整理日 | 2026-11-30 |
| 文書更新日 | 2026-12-03（対応DBをuser_version=1・8テーブルに統一。R03～R05の保護を維持し、DDL・実DBの変更なし） |
| 基準 | 2026-11-26承認の8テーブル・得点枠・代打範囲・無効化・回戦状態・PK/FK |
| 実DB | [hanafuda_cards.db](hanafuda_cards.db)：8テーブル・38カラム、PRAGMA user_version=1 |
| DDL | [札マスタ初期化SQL](../hanafuda_cards.sql)、[001_add_game_tables.sql](migrations/001_add_game_tables.sql) |
| 検証 | [verify-schema.mjs](verify-schema.mjs)：12項目。実DBは読み取り専用、テストデータはメモリ上 |
| 関連資料 | [要件定義](../phase1-requirements.md)、[機能仕様](../phase1-functional-spec.md) |

本書にDBの案内・論理設計・物理設計を統合する。現行DBは実装済みで、cardsは48行、残る7テーブルは0行。Javaアプリの得点計算・入力検証・保存操作は[STEP 5](../phase1-guide.md)まで実装・検証済み。現行の実DBへテストデータは追加していない。

## 1. 設計方針

- 同じSQLiteファイルに札マスタ・プレイヤー・試合・成績を保存し、別のプレイヤー用DBは作らない。
- 人物は全試合共通のplayer_id、試合内の3つの得点枠はseat_no=1～3で識別する。各確定回戦は異なる3人・3枠・48枚。
- 代打は回戦間のみ。同じ枠の歴代担当者を登録し、本人の復帰も可能。同一試合の別枠移籍、同一回戦の共同担当、チーム名マスタは対象外。
- 試合順位は3枠の累計で計算し、個人成績は実際に担当した確定回戦だけから計算する。
- playersの現在名は改名可。game_playersに参加登録時の名前を固定保存し、改名で過去表示名を更新しない。代打は加入時の名前、復帰時は既存の固定名を使う。
- players.is_activeで新規試合・代打候補を制御し、無効化後も過去履歴を保持する。
- roundsにstatus列を設けず、行の存在で確定済みを表す。入力途中は保存しない。
- 3・6・9・12回戦、JSON入力、16役・4例外・得点式、負の得点、競技順位方式は採用仕様に従う。

## 2. 札マスタとファイル構成

| ファイル | 内容 |
|---|---|
| [hanafuda_cards.db](hanafuda_cards.db) | 現行SQLite。全8テーブル、cardsは6カラム・48件。残る7テーブルは空 |
| [hanafuda_cards.sql](../hanafuda_cards.sql) | 空のSQLiteへcardsを作成して48件投入する初期化SQL |
| [hanafuda_cards.csv](../hanafuda_cards.csv) | 同一内容の札マスタ一覧 |

| カラム | 内容 | 例 |
|---|---|---|
| card_id | 札ID・主キー | 1 |
| month | 月 | 1 |
| name | 札名 | 松に鶴 |
| card_type | 光札／種札／短冊札／カス札 | 光札 |
| points | 札点20／10／5／1 | 20 |
| image_path | 1札1画像の相対パス | cards/01.png |

2026-11-26の検証では札マスタSQLをメモリDBへ実行し、CSV・現行SQLiteの全48行と一致した。各月4枚、光5／種9／短冊10／カス24、札点264、画像パス48種類を確認。現行DBの `PRAGMA integrity_check` は `ok`、`foreign_key_check` は0件。実際のFK・重複拒否・CASCADE等はメモリ上のテストで12項目を確認した。

画像列は1札1画像の `image_path` を使用する。画像パスは論理的な相対パスであり、画像本体の存在・内容・格納先との対応は今回確認しない。Phase1では画像本体を実行条件にしない。

対応スキーマはuser_version=1・既存8テーブルのみ。札マスタSQLと[8テーブル構築用SQL](migrations/001_add_game_tables.sql)を組み合わせて新規DBを準備する。SQL適用途中の状態は正式DBとして公開せず、既存DBへの再適用や非対応DBの変換は行わない。必要な処理と検証・保護方針は第10章を参照。

## 3. テーブルの役割

| No. | テーブル | 1行の意味 | 主な役割 | 件数の目安 |
|---:|---|---|---|---|
| ① | `cards` | 1枚の花札 | 札点・月・札名・画像パスの共通マスタ | 全体で48件 |
| ② | `players` | 1人の登録プレイヤー | 複数試合をまたぐ個人ID、現在名、利用状態 | 人数に応じて増加 |
| ③ | `games` | 1つの試合 | 予定回戦数、進行・終了状態、開始日時 | 1試合につき1件 |
| ④ | `game_players` | ある試合に登録された1人（1得点枠に所属） | マスタとの紐付け、試合当時の固定表示名 | 開始時3件、代打加入で4件以上可 |
| ⑤ | `rounds` | 1つの確定回戦 | 存在・欠番・関連データの親 | 1試合につき0～予定回戦数 |
| ⑥ | `round_results` | 1回戦の1得点枠を担当した1人の計算結果 | `player_id` と `seat_no`を紐付ける**担当記録** | 確定回戦につき3件 |
| ⑦ | `captured_cards` | 1回戦で1人が獲得した1枚の札 | 48枚の配分を記録 | 確定回戦につき48件 |
| ⑧ | `round_yaku_results` | 1回戦の1人の成立役1つ | 成立役・加算対象・役点の履歴 | 成立役数による（0件以上） |

## 4. カラム・型・主キー

PK＝主キー、FK＝外部キー、UQ＝一意制約。以下は現行user_version=1のDBとDDLに対応する。

### ① cards（6カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| card_id | 札ID1～48 | **PK** | INTEGER・NOT NULL |
| month | 1～12月 | — | INTEGER・NOT NULL |
| name | 札名 | — | TEXT・NOT NULL |
| card_type | 光札／種札／短冊札／カス札 | — | TEXT・NOT NULL |
| points | 札点 | — | INTEGER・NOT NULL |
| image_path | PNG画像の相対パス | — | TEXT・NOT NULL |

### ② players（4カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **player_id** | 全試合共通・自動発行する個人ID | **PK** | INTEGER PRIMARY KEY（自動採番） |
| player_name | 現在の表示名。変更可 | — | TEXT・NOT NULL |
| created_at | 登録日時 | — | TEXT・NOT NULL・DEFAULT `strftime('%Y-%m-%dT%H:%M:%fZ', 'now')` |
| is_active | 1:有効／0:無効。新規試合・代打候補からの除外に使用 | — | INTEGER・NOT NULL・DEFAULT `1` |

`player_name` は同名を許可するためUNIQUEにしない。プレイヤーIDは変更しない。無効化しても過去の成績は保持する。

### ③ games（4カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **game_id** | 試合ID | **PK** | INTEGER PRIMARY KEY（自動採番） |
| total_rounds | 予定回戦数3/6/9/12 | — | INTEGER・NOT NULL・DEFAULT `12` |
| status | IN_PROGRESS／COMPLETED | — | TEXT・NOT NULL・DEFAULT `'IN_PROGRESS'` |
| started_at | 試合開始日時 | — | TEXT・NOT NULL・DEFAULT `strftime('%Y-%m-%dT%H:%M:%fZ', 'now')` |

### ④ game_players（4カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **game_id** | 試合ID | **複合PKの一部・FK** | INTEGER・NOT NULL |
| **player_id** | 登録プレイヤーID | **複合PKの一部・FK** | INTEGER・NOT NULL |
| **seat_no** | 試合内の得点枠1・2・3 | **参照用複合UQの一部** | INTEGER・NOT NULL |
| player_name_at_game | 参加登録時点の固定名（スナップショット） | — | TEXT・NOT NULL |

- **PK：`(game_id, player_id)`**。同一プレイヤーを同一試合へ二重登録できない。
- **FK：`game_id → games.game_id`**、**`player_id → players.player_id`**。
- **参照用一意キー：`UNIQUE (game_id, player_id, seat_no)`**。既存PKで一意性は論理的に保証されるが、後述の`round_results`から**3列を組み合わせてFK参照するため**同じ列組のUNIQUE制約を実装する。
- **`UNIQUE(game_id, seat_no)`は設定しない。** 同じ枠に歴代の担当者（本人・代打）が複数人所属できなくなるため。
- `player_name_at_game` は、試合参加登録時のマスタ名をコピーし、**マスタ名の改名では更新しない**。代打が第5回戦から加入した場合はその加入時の名前を保存する。
- 一人の`player_id`を同一試合の別枠へ移すことは、現行の対象外とする。

### ⑤ rounds（2カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **game_id** | 試合ID | **複合PKの一部・FK** | INTEGER・NOT NULL |
| **round_no** | 第1～予定回戦数 | **複合PKの一部** | INTEGER・NOT NULL |

- **PK：`(game_id, round_no)`**。
- **FK：`game_id → games.game_id`**。
- 入力中は保存しないので、行の存在で確定済みを表す。削除すると欠番となり、他の回戦番号を振り直さない。

### ⑥ round_results（7カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **game_id** | 試合ID | **複合PKの一部・複合FKの一部** | INTEGER・NOT NULL |
| **round_no** | 回戦番号 | **複合PKの一部・複合FKの一部** | INTEGER・NOT NULL |
| **player_id** | その回戦を実際に担当したプレイヤー | **複合PKの一部・複合FKの一部** | INTEGER・NOT NULL |
| **seat_no** | 担当した得点枠（1～3） | **複合UQの一部・複合FKの一部** | INTEGER・NOT NULL |
| card_points | 当該担当者の札点 | — | INTEGER・NOT NULL |
| yaku_points | 例外適用後の役点 | — | INTEGER・NOT NULL |
| round_score | 当該枠の回戦得点 | — | INTEGER・NOT NULL |

- **PK：`(game_id, round_no, player_id)`**。同じ回戦に同じ人を二重登録できない。
- **UQ：`(game_id, round_no, seat_no)`**。同じ回戦の同じ枠に2人を登録できない。
- **FK①：`(game_id, round_no) → rounds(game_id, round_no)`**。
- **FK②：`(game_id, player_id, seat_no) → game_players(game_id, player_id, seat_no)`**。担当者が当該試合・当該枠に登録済みであることをDBで検証する。参照元3列と参照先3列の組を一致させるため、上記④に参照用UNIQUEを設ける。
- 3枠であることを`UNIQUE`と枠番号の範囲制限で**3件以下**にはできるが、**必ず3件存在すること**はJava側で確認する。
- `seat_no`を④と⑥の両方に置くのは、担当した枠の履歴を各回戦に記録し、さらに「同一回戦・同一枠の重複」をDB制約で防ぐための**意図的な重複**。FK②で食い違いを防ぐ。

### ⑦ captured_cards（4カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **game_id** | 試合ID | **複合PK・複合FKの一部** | INTEGER・NOT NULL |
| **round_no** | 回戦番号 | **複合PK・複合FKの一部** | INTEGER・NOT NULL |
| **player_id** | この札を取得した当該回戦の担当者 | **複合FKの一部** | INTEGER・NOT NULL |
| **card_id** | 取得した札ID | **複合PKの一部・FK** | INTEGER・NOT NULL |

- **PK：`(game_id, round_no, card_id)`**。同一試合・同一回戦内で同じ札を2人に登録することを禁止する。**別回戦・別試合では同じ札IDを再利用可能**。
- **FK①：`card_id → cards.card_id`**。
- **FK②：`(game_id, round_no, player_id) → round_results(game_id, round_no, player_id)`**。当該回戦に実際に参加した人だけが札を持てる。これにより、当該回戦に出場しなかった過去の代打へ札を割り当てる誤りを防ぐ。
- 取り札が0枚の担当者には行が存在しない。`round_results`にはその担当者の得点行を保存する。

### ⑧ round_yaku_results（7カラム）

| カラム | 意味 | キー | 型・必須・既定値 |
|---|---|---|---|
| **game_id** | 試合ID | **複合PK・複合FKの一部** | INTEGER・NOT NULL |
| **round_no** | 回戦番号 | **複合PK・複合FKの一部** | INTEGER・NOT NULL |
| **player_id** | その回戦の役成立者 | **複合PK・複合FKの一部** | INTEGER・NOT NULL |
| **yaku_code** | 英字の役コード | **複合PKの一部** | TEXT・NOT NULL |
| yaku_name | 役名（判定時の情報を保存） | — | TEXT・NOT NULL |
| yaku_points | 所定役点 | — | INTEGER・NOT NULL |
| is_applied | 1=役点に加算、0=重複例外で除外 | — | INTEGER・NOT NULL |

- **PK：`(game_id, round_no, player_id, yaku_code)`**。同一回戦で同一人物の同一役を重複登録しない。
- **FK：`(game_id, round_no, player_id) → round_results(game_id, round_no, player_id)`**。実際に出場した担当者にのみ役が属する。
- 成立した役だけ保存。加算対象外も`is_applied=0`で保存。役がない人は0行でよい。

カラム数はcards 6、players 4、games 4、game_players 4、rounds 2、round_results 7、captured_cards 4、round_yaku_results 7の計38。

新規7テーブルの必須値はNOT NULLとする。`players.player_id` と `games.game_id` はSQLiteのINTEGER PRIMARY KEYによる自動採番を用いる。登録済みIDは通常操作で変更しない。cardsの6カラム・48行は元の定義のまま保持した。

登録・開始日時はTEXTのUTC日時を `YYYY-MM-DDTHH:MM:SS.SSSZ` 形式で自動設定する。表示時に日本時間等へ変換する。Java側も同じ形式を使い、並び順とタイムゾーンをそろえる。

## 5. 一意制約とCHECK

| 対象 | 制約 |
|---|---|
| cards | card_idは1～48、monthは1～12、nameは空文字不可。card_typeは光札・種札・短冊札・カス札で、それぞれpointsを20・10・5・1に対応させる |
| game_players | `UNIQUE(game_id,player_id,seat_no)`。3列FKの参照先として設ける |
| round_results | `UNIQUE(game_id,round_no,seat_no)`。同一回戦の同じ枠に2人を登録できない |
| プレイヤー名・固定表示名 | 前後のASCII空白を除いた長さ1～255をCHECK。Unicodeを含む空白処理・保存前の正規化はJavaで行う。同名は許可 |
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

## 6. 外部キーと削除動作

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

## 7. ER図と正規化の確認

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

## 8. 代打と集計の具体例

例：試合100の得点枠2は第1～4回戦までplayer_id=18、以後第5・6回戦はplayer_id=20、第7回戦にplayer_id=18が復帰。

**game_players（試合に参加した履歴、名前は固定）**

| game_id | player_id | seat_no | player_name_at_game |
|---:|---:|---:|---|
| 100 | 17 | 1 | 田中 |
| 100 | 18 | 2 | 佐藤 |
| 100 | 19 | 3 | 鈴木 |
| 100 | 20 | 2 | 高橋 |

**round_results（回戦ごとの実際の担当者）**

| game_id | round_no | seat_no | player_id | round_score（例） |
|---:|---:|---:|---:|---:|
| 100 | 4 | 2 | 18 | 20 |
| 100 | 5 | 2 | 20 | -10 |
| 100 | 6 | 2 | 20 | 30 |
| 100 | 7 | 2 | 18 | 15 |

※表は得点枠2の一部のみ。各回戦では必ず残りの2枠にも回戦得点があり、合計0になる。

- **枠2の上記4回戦の累計**：20－10＋30＋15＝**55点**。
- **player_id=18の上記2回戦の平均**：(20＋15)／2＝**17.5点／回戦**。
- **player_id=20の上記2回戦の平均**：(－10＋30)／2＝**10点／回戦**。
- 佐藤が後日マスタ上の名前を改名しても、試合100の表示名は「佐藤」のまま。以後に新規参加する別試合では新名称を保存。
- 複数人が同じ枠に所属するのは許可するが、**同一回戦で同じ枠に複数の結果は登録できない**。

## 9. DB制約とJavaの責任分担

| 条件 | 実装したDB制約 | Javaの検証 |
|---|---|---|
| 個人IDの重複禁止 | `players.player_id` PK | 採番の例外処理 |
| 同名のプレイヤー | 名前をUNIQUEにしない | 1～255文字、前後空白処理 |
| 試合内で同じ人を二重登録しない | `game_players(game_id, player_id)` PK | 新規加入時に重複確認 |
| 同じ枠に歴代の担当者が複数存在 | `seat_no`単独にUNIQUEを付けない | 同じ試合では別枠移籍を受け付けない |
| 1回戦・同一枠に1人だけ | `UNIQUE(game_id, round_no, seat_no)` | 3つの枠が1,2,3を構成するか |
| 当該枠に所属しない人の回戦結果 | `round_results`の3列複合FK | 入力時の担当者・席の照合 |
| 各回戦3件の結果が必ず存在 | UNIQUEと枠番号制約で上限を設定 | **3件あること（不足なし）**を保存前に確認 |
| 48枚を重複なく割り当てる | `captured_cards(game_id,round_no,card_id)` PK | **48枚が全て存在**することを保存前に確認 |
| 未参加者の取り札・役を防ぐ | 子から `round_results` への複合FK | 役判定と取り札の対応 |
| 札点264・回戦得点合計0 | 行ごとの数値型はDBで制約可能 | **複数行の総和**を計算・検証 |
| プレイヤーの過去表示名固定 | `game_players`に名前スナップショット保存 | マスタ名変更時に旧行を更新しない |
| 個人平均得点 | 保存テーブル不要 | `player_id`で `round_results` のAVG(round_score)を算出 |
| 枠別順位 | 保存テーブル不要 | `seat_no`でround_scoreを合計し競技順位を算出 |
| 削除後の欠番・試合状態 | PKとFKで参照不整合を防止 | 最小未登録番号・IN_PROGRESS/COMPLETED再計算 |

**参照制約の有効化：** SQLiteで実装する際は、接続ごとに `PRAGMA foreign_keys = ON;` を有効にし、テストでも `PRAGMA foreign_key_check;` を実行する。外部キーの参照先に指定する列組は、PKまたは一致するUNIQUEが必要になる。

人物の改名・無効化は[機能仕様F-16](../phase1-functional-spec.md#f-16-プレイヤーマスタ管理)の共通Javaガードで制御する。対象player_idのgame_playersとgamesを結合し、IN_PROGRESSの所属が1件でもあればUPDATEを拒否する。出場0件でも対象とし、round_resultsでは判定しない。判定とUPDATEは同じBEGIN IMMEDIATE内で行い、変更可否フラグ・列・テーブル・トリガーは追加しない。全試合終了・回戦削除後の最新状態で再判定し、既存の8テーブル・user_version=1を維持する。

**保存順序：** `rounds` → `round_results` → `captured_cards`・`round_yaku_results`。修正時は関連行を安全な順序で削除・再挿入する。新規・修正・削除は同じトランザクションで扱う。回戦削除はroundsから結果・取り札・成立役へのCASCADEを使用する。

### 9.1 保存値の検算

48枚・札点合計264・回戦得点合計0に加え、各担当者について次を保存前に確認する。外部から与えられた点数をそのまま保存しない。

- `card_points` ＝その人の `captured_cards` と `cards` から求めた札点合計。
- `yaku_points` ＝その人の成立役のうち `is_applied=1` の所定役点合計。成立役・適用フラグはJavaの16役・4例外の判定と一致すること。
- `round_score` ＝自分の札点－88＋自分の役点×2－他2人の役点合計。

保存直前の試合・回戦・所属枠検証、親子行の更新、試合状態更新を同じトランザクションで完結させる。総和0だけでは個人間の誤配点を検出できない。

### 9.2 集計と代打の注意点

- 個人平均は `round_results` に対する `AVG(round_score)` を用いる。整数の `SUM(round_score) / COUNT(*)` は小数を切り捨てる。20点と15点なら17.5点、0件ならNULL（未算出）。Javaでも整数除算を避ける。
- 得点・参加回数は回戦結果だけから集計する。取り札・役明細を同時にJOINすると件数が増殖し、INNER JOINでは札0枚・役0件の担当回戦を失う。必要な明細は事前集計してLEFT JOINする。同じ得点の別回戦を消す `SUM/AVG(DISTINCT round_score)` は使わない。
- 固定名を参照するときは `round_results` と `game_players` の `game_id, player_id, seat_no` を一致させる。枠だけでJOINすると歴代担当者の人数分に得点が重複する。
- 枠別累計・順位は常に3枠で算出する。`game_players` の行数を得点枠数や個人の参加回戦数として数えない。
- `game_players` は所属者の記録であり「次回戦の予定担当者」は保持しない。選択は未確定入力として扱い、再開時にJSONで再指定する。実出場は `round_results` の確定行だけを用いる。
- 子行を明示的に削除する場合の順序は成立役・取り札→回戦結果→回戦。物理設計では回戦からのCASCADEを採用した。修正時も参照関係を守り、全変更を1トランザクションで行う。
- 個人ID、所属枠、試合参加登録時の名前を通常のマスタ改名や代打登録で変更しない。採用ルール・札マスタも現段階では固定し、将来変更する場合は既存の確定結果への影響を別途設計する。

### 9.3 保存せずに求める情報

| 情報 | 求め方 |
|---|---|
| 確定回戦数 | 対象試合のrounds行数 |
| 次の登録番号 | 1～total_roundsのうちroundsにない最小番号 |
| 取り札枚数 | captured_cardsを回戦・担当者別に集計 |
| 枠別累計・順位 | round_resultsを指定回戦番号以下・seat_no別に集計。0回戦では順位未確定 |
| 個人平均 | round_resultsをplayer_id別にAVG。0件はNULL（未算出） |
| 次回戦の親 | 各回戦の親枠は最初からA→B→C→A→…で固定。回戦番号rに対応する固定枠を`((r - 1) % 3) + 1`で参照する（1=A、2=B、3=C）。未登録状況によって割当てを変更しない。対象回戦の該当枠の担当者が親を務める。得点・同点に依存せず、全予定回戦確定時は次回戦なし |
| 勝者 | 試合終了時の3枠累計1位の全枠 |
| 交代経過 | round_resultsを回戦順に読んだ各枠の担当者の変化 |

入力途中の札・予定担当者、旧修正履歴、画像本体・AI認識情報は保存しない。親も保存せず回戦番号から算出し、A→B→Cを繰り返す。代打・復帰でも枠の順序は変えない。次回戦の担当者確認前は親枠だけを確定し、人物は候補とする。保存済み回戦の親の人物は該当回戦の担当記録から求める。


## 10. 初期化と保存操作

対応するSQLiteスキーマはuser_version=1・既存8テーブルのみとする。通常利用・バックアップ復元・正式登録の対象は、版・全構造・PK/FK等の制約・48枚のマスタ・保存データの整合性がすべて正常なDBに限る。版番号だけを1に書き換えたり、非対応DBへ初期化SQLを適用したりしない。

新規DB準備には[札マスタSQL](../hanafuda_cards.sql)と[8テーブル構築用SQL](migrations/001_add_game_tables.sql)の両方が必要である。前者がcardsと48枚を作成し、後者が残り7テーブル・索引を作って最終的にuser_version=1を設定する。後者の名称・配置だけを理由に削除しない。既存DBを入力とする単独適用手順は提供しない。

現行JavaのSqliteDatabase.initializeは新規ファイル限定で、外側の1トランザクション内で両SQLを順に実行する。SQL内のBEGIN／COMMIT等を重複実行しない処理と、48枚のマスタ読込み検証を使用する。現行のCLI initはこの入口を利用し、既存ファイルへの実行は拒否する。構造・制約・索引と札マスタは変更しない。

Phase2では本当の初回／許可された明示作成を確認し、両OSロックと初期化の事前管理記録を取得・保存したうえで、未公開一時DB内の準備を行う。version 1・8テーブル、PK/FK・制約、重複なし48枚・各月4枚・札点264・既存マスタ／画像対応、quick_check・必要な整合性検査・foreign_key_checkの全検証成功後だけ正式パスへ非上書き公開する。札マスタだけの中間状態は正式DBとして使用しない。初期化中断は処理ID・対象・未公開性・ユーザーデータ不在の証拠と照合し、安全なretry-initializationでのみ再試行する。任意の既存DBを作成途中と推測しない。

起動はLifecycleProcessLock→DatabaseProcessLockを取得し、アプリによる領域作成前状態と両ロック後の再確認で判定する。どちらかの必要ロック取得失敗ではDBも管理記録も更新せず、FAILEDも書き込まない。正常・例外終了では処理・接続終了後に逆順解放し、ロックファイルの存在だけを使用中の根拠にしない。通常CLI更新は管理記録を扱わずDB別ロックのみ、別DBの通常更新と真の読取り専用操作は維持する。外部DBツールの直接更新をOSロックが完全禁止するとは扱わない。

手動バックアップ・現行版復元は[利用ガイド](../phase1-guide.md#dbの手動バックアップと復元)に従う。元DB一式・管理記録・ログを保全し、物理／論理検証・記録済みハッシュ照合後に別未使用パスへコピーする。repair-registryはDBを変更せず、元失敗対象・ID・履歴・バックアップ・復元先を両ロック下で照合し、復元前後パス・元失敗履歴を保持して管理記録を原子的に更新する。コマンド終了後、復元先を使う通常起動のS00再検証でのみREADYとし、履歴・成績確認と最小未登録回戦からの再開を行う。DBに復旧管理テーブルを追加しない。

アプリ更新とDBスキーマ変更を分け、Phase2ではスキーマ変換を行わず、DB・管理記録・設定・バックアップを維持する。実際にスキーマ変更が必要になった時点で新たに設計する。

回戦確定はrounds→round_results→captured_cards／round_yaku_resultsの順で保存する。修正・削除・games.status更新、担当者／48枚／得点・役の検証、BEGIN IMMEDIATE・rollback・CASCADEは既存どおり同一トランザクションで行う。Phase1の固定名・代打・平均・順位等の契約を変更しない。コード・SQL調査の分類と後続整理対象は[システム設計14.6](../phase2-design.md)を参照する。

## 11. インデックス

PK・UNIQUEのインデックスに加え、プレイヤーの参加履歴、試合の日時順、個人成績、所属者の参照確認、取り札の担当者別取得、札マスタの参照確認、個人の役履歴に対応する7本を追加する。DDLの `idx_` で始まる定義を参照する。小規模なデータを前提に、未計測の性能値や追加の集計キャッシュは設けない。

| 明示作成インデックス | 対象列 |
|---|---|
| idx_game_players_player | game_players(player_id) |
| idx_games_started | games(started_at DESC, game_id DESC) |
| idx_round_results_player | round_results(player_id, game_id, round_no) |
| idx_round_results_membership | round_results(game_id, player_id, seat_no) |
| idx_captured_cards_result | captured_cards(game_id, round_no, player_id) |
| idx_captured_cards_card | captured_cards(card_id) |
| idx_round_yaku_results_player | round_yaku_results(player_id, yaku_code, game_id, round_no) |


## 12. 検証方法と結果

Node.js 22.13以降の組み込み `node:sqlite` を使い、プロジェクト直下で `node db/verify-schema.mjs` を実行する。Nodeは開発時の検証だけに使用し、アプリの実装言語はJavaのまま。

2026-11-26に12項目すべて成功し、2026-11-30の資料整理時にも再実行して12項目すべて成功。新規メモリDBの8テーブル構築、再適用の拒否、札マスタ保持、8本のFK、代打と復帰、同枠・同人・札の重複拒否、参照先不正、値制約、名前履歴・無効化、小数平均、失敗時ロールバック、回戦削除のCASCADEを確認した。実DBは読み取り専用で健全性と定義を確認し、テスト用データはメモリ上だけに作成した。

検証データの一部の点数はDB制約・集計専用の仮数値であり、Javaの役判定・得点計算のテストを兼ねない。ゲームルールのJava検証は[STEP 4](../step4-test-results.md)、JSON・SQLiteの通しテストは[STEP 5](../step5-test-results.md)で実施済み。検証用Javaクラスを使用し、JUnitは未導入。
