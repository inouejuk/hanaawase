# 花札得点計算アプリ DB設計の案内

更新日：2026-11-26

現在の実DBは **8テーブル・38カラム、user_version=1**。利用者が承認した得点枠・代打範囲・無効化・回戦状態・PK/FKを反映し、既存cardsを保持して残る7テーブルを追加した。DB制約は検証済みで、Javaの得点計算・保存操作はこれから実装する。

## 1. 資料の参照順

| 資料 | 位置付け |
|---|---|
| ルートの「# 花札得点計算アプリ：開発方針と採用ルール.txt」 | Java・SQLite、Phase1～3、16役・4例外・得点式の基準 |
| [要件Ver.1.0](phase1-requirements_v1.0.md)・[機能仕様Ver.1.0](phase1-functional-spec_v1.0.md) | 2026-11-24の承認済み基準。プレイヤー管理の旧仕様は後継の変更対象 |
| [要件Ver.1.1](phase1-requirements_v1.1-draft.md) | 承認済みのプレイヤー管理要件。ファイル名のdraftは既存参照のため維持 |
| [機能仕様Ver.1.1](phase1-functional-spec_v1.1-draft.md) | player_id、固定表示名、個人成績、代打の承認済み仕様 |
| [DB論理設計Ver.0.2](db-logical-design_v0.2-pk-fk.md) | 8テーブルの役割・カラム・承認済みPK/FK・検証責任 |
| [SQLite物理設計Ver.1.0](db-physical-design_v1.0.md) | 型・制約・削除方式・正規化・ER図・インデックス・移行・検証結果 |
| [DB論理設計Ver.0.1](db-logical-design.md)・`../md/` の資料 | 7テーブル時代の検討履歴 |
| `../DB設計old/` | 画像列統合前の保存用資料・SQL・CSV・DB |

## 2. 実装済みの札マスタ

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

2026-11-26の検証では札マスタSQLをメモリDBへ実行し、CSV・現行SQLiteの全48行と一致した。各月4枚、光5／種9／短冊10／カス24、札点264、画像パス48種類を確認。移行後の `PRAGMA integrity_check` は `ok`、`foreign_key_check` は0件。実際のFK・重複拒否・CASCADE等はメモリ上のテストで12項目を確認した。

`image_large`／`image_small` は `DB設計old` だけの旧7カラム仕様であり、現行の画像列は `image_path`。画像パスは論理的な相対パスであり、画像本体の存在・内容・格納先との対応は今回確認しない。Phase1では画像本体を実行条件にしない。

札マスタSQLは空のDB用であり、既存cardsのあるDBへ再実行しない。7テーブル追加は [移行SQL](migrations/001_add_game_tables.sql) を一度だけ使用する。現行DBには適用済み。移行前のcardsのみのDBは [バックアップ](backups/hanafuda_cards_before_001.db) に保持した。

## 3. 実装済みの8テーブル

| テーブル | 1行の単位 | 実装状況 |
|---|---|---|
| cards | 1枚の札 | 実装済み |
| players | 1人の登録プレイヤー | 実装済み・データ0件 |
| games | 1試合 | 実装済み・データ0件 |
| game_players | 試合に登録する人物・所属枠・固定表示名 | 実装済み・データ0件 |
| rounds | 1確定回戦 | 実装済み・status列なし・データ0件 |
| round_results | 1回戦を担当した1人・1枠の得点 | 実装済み・データ0件 |
| captured_cards | 1回戦で1人が獲得した1枚 | 実装済み・データ0件 |
| round_yaku_results | 1回戦の1人の1成立役 | 実装済み・データ0件 |

各確定回戦は異なる3人・3枠、取り札48件、結果3件、成立役0件以上。代打で試合全体の人数が増えても、回戦の人数は3人のまま。試合順位は枠別、個人平均・役履歴は実担当者別に集計する。

## 4. 次に具体化する事項

承認済みの5項目とDB物理設計・移行・制約テストは完了した。次はJavaの入力検証・16役・4例外・得点計算・JSON・保存・修正削除・試合状態更新・個人成績とJUnitを実装する。Phase2の画面とPhase3の写真認識はその後の工程。DBへの直接SQLで必須の3結果・48枚や試合状態を自動保証するものではなく、Javaのトランザクション処理で保証する。

## 5. 共有会話の確認

指定リンクは <https://chatgpt.com/share/e/6b07dc00-f558-83e8-933f-a93c731abc0f>。利用者が提示した会話本文で基本方針を照合し、その後に示された承認画像の5項目すべてを設計へ反映した。検証コードは [verify-schema.mjs](verify-schema.mjs) を参照する。
