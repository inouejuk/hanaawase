# 花札得点計算アプリ Phase2 STEP03 システム設計・Phase1との接続設計

| 項目 | 内容 |
|---|---|
| 作成日 | 2026-12-02 |
| 工程 | STEP03 システム設計・Phase1との接続設計 |
| 状態 | 実装前の設計案。技術構成、責務、通信、状態、既存処理への接続を定義する |
| 基準 | [Phase2要件定義](phase2-requirements.md)、[Phase2画面設計](phase2-screen-design.md) |
| 既存仕様 | [Phase1機能仕様](phase1-functional-spec.md)、[Phase1利用ガイド](phase1-guide.md)、[計算設計](scoring-design.md)、[DB設計](db/DB設計.md) |
| 成果物 | 本書 `phase2-design.md`。コード、DB、既存サンプルの変更・テスト実施は含まない |

## 1. 設計方針と対象範囲

指定されたJava／Spring Boot／Thymeleaf／HTML／CSS／JavaScript／SQLite／Maven／GitHub Actionsを起点に検討し、この構成を採用する。Spring MVCによる画面表示と、サーバーの一時的な入力状態を組み合わせる。JavaScriptは札の選択・解除や処理中表示を担当し、検証・得点計算・保存の最終判断はJavaが行う。

Phase1のJavaクラスを同じプロセスから直接呼び出す。画面からコンソールコマンドを起動したり、一時JSONファイルを作成して取り込ませたりする構成にはしない。計算ルールとSQLiteの8テーブル・`user_version=1`を維持する。

対象はS01～S13、D01～D05とP2-F01～11。写真認識、手番再現、未確定入力の永続化、公開インターネットへのサービス提供は今回の範囲外とする。実装はSTEP05～09、テストケースの具体化はSTEP04、総合テストはSTEP10で行う。

## 2. 技術構成

| 技術 | 用途・採用方針 | Phase1への影響 |
|---|---|---|
| Java | Java 21を継続。入力検証、画面用データ生成、既存アプリケーション処理の呼出し | `scoring`の計算・役定義を継承 |
| Spring Boot | Spring MVCと組込みWebサーバー、設定・依存注入、実行可能JAR | Web専用の起動クラスを追加。既存`Main`はCLIとして維持 |
| Thymeleaf | JavaのViewModelからHTMLを生成。フォーム、エラー、結果・履歴の表示 | 計算・保存クラスにテンプレート処理を入れない |
| HTML | 日本語の画面構造、フォーム、札のチェックボックス、確認ダイアログ | 画面ID・項目はSTEP02に従う |
| CSS | 幅320px以上、月別4列、4ボタン2列、44px以上の操作領域 | 画面共通スタイルを追加 |
| JavaScript | 札選択の即時反映、月別枚数、A札の選択禁止、破棄確認、送信制御 | 得点計算を複製しない |
| SQLite | 既存の8テーブル、PK/FK、トランザクションを継承 | 平均・累計・途中入力・予定担当者のテーブルや列を追加しない |
| Maven | 依存関係管理、コンパイル、テスト、JAR作成 | 現行POMを拡張し、CLIとWebの両起動を検証 |
| GitHub Actions | Phase1回帰検証、Phase2の単体・結合・画面テスト | 現行CIの検証を引き継ぐ |

### 2.1 フレームワーク・依存関係

Java 21との接続と既存の`com.fasterxml.jackson`コードを考慮し、Spring Boot 3.5系を第一候補とする。3.5系はJava 21を含む実行環境とMaven 3.6.3以上に対応する。[Spring Boot公式システム要件](https://docs.spring.io/spring-boot/3.5/system-requirements.html)

実装開始時に3.5系の保守状況と依存関係の互換性を確認し、採用する具体的なパッチ版をPOMに固定する。保守条件を満たさない場合は、その時点で保守される系統を選び、Jacksonを含むCLI互換性を確認してから決定を記録する。バージョンの自動追従指定は使わない。

追加する依存関係は以下とする。

- `spring-boot-starter-web`、`spring-boot-starter-thymeleaf`、`spring-boot-starter-validation`。
- `spring-boot-starter-security`：ログイン機能は設けず、CSRF対策とセッション保護に使用。開発用の自動生成ログイン画面は出さない設定にする。
- `spring-boot-starter-test`、`spring-security-test`：JUnit・MockMvc等の検証用。
- `sqlite-jdbc`は既存のJDBC処理に使用。JacksonはBootの依存管理と現行版の差分を確認し、CLIのJSON検証仕様が維持される組合せに固定する。
- `spring-boot-maven-plugin`でWebのmain classを明示し、`Main`との自動判定競合を避ける。

DBアクセスは既存JDBCを継続する。JPA、自動DDL生成、Spring管理の別トランザクションは導入しない。標準リソース配置とJAR実行は公式の[Servlet Web Applications](https://docs.spring.io/spring-boot/3.5/reference/web/servlet.html)・[Packaging Executable Archives](https://docs.spring.io/spring-boot/3.5/maven-plugin/packaging.html)に従う。

## 3. 全体構成と責務

```mermaid
flowchart TD
    Browser["PC・スマートフォンのブラウザ\nHTML / CSS / JavaScript"]
    Web["Spring MVC Controller\nフォーム受付・Thymeleaf表示・エラー変換"]
    Draft["DraftStore\nセッション内の未確定入力・戻り先"]
    App["Webアプリケーション層\n入力検証・C算出・Phase1入力への変換"]
    Service["GameService\n試合・人物・回戦・履歴・成績"]
    Calc["RoundCalculator\n札点・16役・4例外・回戦得点"]
    DBAccess["SqliteDatabase\n接続・BEGIN IMMEDIATE・commit / rollback"]
    DB[("SQLite\n既存8テーブル")]
    Browser --> Web
    Web --> Draft
    Web --> App
    App --> Service
    Service --> Calc
    Service --> DBAccess
    DBAccess --> DB
```

| 層・追加予定クラス | 責務 | 持たせない責務 |
|---|---|---|
| `WebApplication`、`WebConfig` | 起動、DBパス設定、既存サービスのBean登録、静的配信 | DBの自動初期化 |
| `PlayerController` | S01・S13、人物フォーム、試合開始 | SQL、平均の独自定義 |
| `RoundInputController` | S02～S05、編集・確認・確定、保存状況照会 | 得点ルール |
| `GameController` | S06～S12、結果・履歴・再開・代打・削除 | 画面値による試合状態の決定 |
| `RoundDraftService`、`DraftStore` | draft作成・段階遷移・依存入力無効化・戻り先保持 | DBへの途中保存 |
| `WebRoundValidator` | 同月0・2・4枚、入力構造、C補集合、段階の確認 | Phase1の役判定の置換 |
| `RoundInputMapper` | A/B/Cの枠と実担当者を`RoundInput`へ変換 | 名前による人物識別 |
| `WebGameFacade` | 上記を調整し、保存・修正・再開・代打を既存サービスへ接続 | Controllerから独立した別のDB更新経路 |
| `GameService` | 既存の計算・一括保存・集計・照合。必要な原子的ガードを追加 | HTTP、セッション、画面文言 |
| `PlayerSummary`、画面用ViewModel | 一覧平均・表示名・表示用丸め・エラー情報 | 表示値のDB保存 |
| `WebExceptionHandler` | 例外を日本語の画面エラー／HTTP状態へ変換 | SQLやスタックトレースの画面公開 |

`GameService`はDBパスを固定して共有できるが、リクエスト固有の担当者・札・draftをフィールドへ置かない。入力状態は利用セッションとdraft単位で分離する。

## 4. Phase1の現状と接続点

以下は既存ソースを確認した接続先であり、「追加」と記載したものは未実装である。

| Phase2機能 | 既存メソッド／モデル | 接続設計・追加事項 |
|---|---|---|
| 人物の登録・改名・削除 | `registerPlayer`、`renamePlayer`、`deactivatePlayer` | 論理削除を使用。フォーム検証と削除確認を追加 |
| 一覧・平均 | `players(true)`、`personalStats(playerId)` | 一覧用に平均・回戦数・合計を一括取得する`playerSummaries(activeOnly)`を追加 |
| 試合開始 | `startGame(totalRounds, playerIds)` | A/B/C順の3IDを渡す。開始トークンで二重作成を防止 |
| 試合一覧・状態 | `games()`、`game(gameId)` | `nextRoundNo`・`status`を使用。`participants`は所属者一覧で、現在担当者一覧ではない |
| 回戦保存 | `saveRound(RoundInput, false)` | Phase2検証後に呼出し。第9章のガードを同一書込みトランザクションへ追加 |
| 回戦修正 | `saveRound(RoundInput, true)` | 対象回戦・元データ指紋を固定し、競合を検出してから全員分を置換 |
| 回戦削除 | `deleteRound(gameId, roundNo, true)` | D05後だけ実行。元データ指紋のガードを追加 |
| 結果・履歴・累計 | `round`、`summary`、`RoundView`、`Summary` | 保存結果を再取得して表示。参照時の再計算照合も継承 |
| 個人成績 | `personalStats`、`PersonalStats` | 0回戦のnull平均、所属のみの参加履歴、成立／加算回数を区別 |
| 代打・復帰 | `registerSubstitute(gameId, seatNo, playerId)` | 所属の追加・確認に使用。予定担当者の更新はdraft側で行う |
| 計算 | `RoundCalculator.calculate(input, context)` | 保存トランザクション内の既存呼出しを継承。16役・4例外・得点式を変更しない |
| DB処理 | `SqliteDatabase.transaction(write, work)` | 外部キーON、busy_timeout=5000、書込みBEGIN IMMEDIATEを継承 |

### 4.1 入力変換

`ScoreModels`の既存形式を使う。

```java
new RoundInput(gameId, roundNo, List.of(
    new PlayerCards(playerAId, aCardIds),
    new PlayerCards(playerBId, bCardIds),
    new PlayerCards(playerCId, cCardIds)
));
```

`playerAId`等はdraft内の`seatNo → playerId`から取得し、最新の`game_players`で所属を照合する。枠は`RoundContext.seatByPlayer`で決定されるため、入力リストの順番だけで枠を決めない。CはJava側で全マスタIDからA・Bを差し引く。名前・札点・役点・回戦得点は保存要求の信頼対象にしない。

Phase1の`RoundJsonReader`はCLIの入力経路として残す。WebからJSONファイルを経由しない。Phase2の同月枚数検証はWeb入力用の層に置き、既存の計算単体テスト、人工的な配分データ、CLIの過去仕様は維持する。

## 5. 画面・通信設計

### 5.1 通信方式

同一オリジンのHTMLフォームを基本とする。Thymeleafが表示を生成し、JavaScriptが札選択とフォーム送信を補助する。S02～S05の遷移はサーバーのdraftを更新した後、303リダイレクトでGET表示する。保存済み結果のGETではDB更新を行わない。

札選択中はブラウザのチェック状態を使い、「次へ」「戻る」「履歴」などアプリ内の操作で現在の選択をdraftへ反映してから移動する。履歴への移動では検証前の1枚・3枚も保持できるが、次段階への移動は検証を通す。通常リンクだけで選択を失わない実装にする。

### 5.2 URLと操作

下表の`{g}`は試合ID、`{r}`は回戦番号、`{d}`はdraft ID、`{p}`は人物ID。すべて設計上のURLである。

| HTTP・URL | 画面・用途 | 受付・結果 |
|---|---|---|
| GET `/` | S01 | 有効人物、平均、開始フォーム、回戦数初期値12 |
| POST `/players` | D01 | 名前を登録してS01へ |
| POST `/players/{p}/rename` | D02 | 名前を更新してS01へ |
| POST `/players/{p}/deactivate` | D03 | 確認済みの人物を無効化してS01へ |
| GET `/players/{p}/stats` | S13 | 現在名、固定名を含む参加・役履歴 |
| POST `/games` | S01→S02 | 3ID・回戦数・操作トークン。試合作成後に新規draftを作る |
| GET `/games` | S09 | 試合一覧。参照と再開を区別 |
| POST `/games/{g}/resume` | S09→S02/S08 | D04承認後にDBから状態取得。未完了なら新規draft、終了済みなら最終結果 |
| GET `/games/{g}/history` | S10 | 回戦一覧・交代経過。draftを変更しない |
| GET `/games/{g}/rounds/{r}` | S06・S10詳細 | 確定回戦の結果・札・全成立役 |
| GET `/games/{g}/summary` | S07 | 枠別累計・順位、次回戦／最終結果への分岐 |
| GET `/games/{g}/final` | S08 | 全予定番号確定時だけ最終結果を表示 |
| POST `/games/{g}/drafts` | 次回戦へ | 最新の最小未登録番号でdraftを作る。回戦結果は作らない |
| GET `/drafts/{d}/a`、`/b`、`/c`、`/confirm` | S02～S05 | 所有セッション・段階・改訂番号を確認して表示 |
| POST `/drafts/{d}/selection` | 選択保持・前後移動 | 現段階、札IDリスト、移動先、draft改訂番号。移動先は許可済み値のみ |
| POST `/drafts/{d}/confirm-c` | S04→S05 | 現在のCとdraft改訂番号を確認 |
| POST `/drafts/{d}/commit` | S05→S06／修正完了先 | 最終検証、競合検出、計算、一括保存。操作トークン付き |
| GET `/drafts/{d}/save-status` | E09保存状況照会 | 保存済み同内容／未保存／別内容／照会失敗を区別 |
| GET `/games/{g}/rounds/{r}/edit` | S11 | 元担当者・対象回戦を確認。GETでは編集draftを作らない |
| POST `/games/{g}/rounds/{r}/edit` | S11→編集S02 | 指紋付き編集draftを作成。新規入力draftとは分離 |
| POST `/games/{g}/rounds/{r}/delete` | D05 | 確認・元データ指紋・操作トークンを検証して削除 |
| GET `/drafts/{d}/substitute` | S12 | 次回戦の担当者と候補 |
| POST `/drafts/{d}/substitute` | S12→S02 | 枠・人物・D04確認・改訂番号。所属登録と予定担当者更新 |
| POST `/drafts/{d}/discard` | D04 | 承認されたdraftだけ破棄し、許可済みの遷移先へ |

D01～D05は独立したDB機能ではなく、上記の操作前のフォーム／確認ダイアログとする。取消は更新リクエストを送らない。入力が古い場合は409として最新状態の確認を案内する。未知IDは404、型・入力異常は400、CSRF異常は403、DB競合等の一時障害は503を基本とする。

各URLはIDの型・正数・範囲と、対象の存在を検証する。draftはセッション所有を検証し、別セッションのdraftを操作できない。戻り先は`returnContext`の列挙値と対象IDから組み立て、外部URLや任意パスを受け付けない。

## 6. 入力状態と戻り先

### 6.1 保持方式

サーバーのHTTPセッション内に、暗号学的に推測しにくいIDを付けたdraftを保持する。セッションをディスク・DBへ保存しない。ブラウザのlocalStorageやsessionStorageにも札入力を永続化しない。

| draftの項目 | 意味 |
|---|---|
| `draftId`、`revision` | 入力単位と改訂番号。古いタブからの上書きを防ぐ |
| `mode` | `NEW`または`EDIT`。URLやhidden項目だけでは切替不可 |
| `gameId`、`roundNo`、`totalRounds` | 対象を固定。修正を次回戦へ流用しない |
| `playersBySeat` | A/B/Cの予定担当者。所属者一覧とは別 |
| `aCardIds`、`bCardIds` | 検証前を含む選択。重複チェック前にSetへ変換しない |
| `stage`、`confirmedRevision` | 到達段階とC確認時の改訂番号 |
| `baseSnapshot` | 編集開始・入力開始時のDB状態。第9章の競合検出に使用 |
| `returnContext` | 起点画面、起点draft、対象試合・回戦、スクロール位置 |
| `operationToken`、`operationState` | 確定操作と処理中／結果不明／完了の追跡 |

一時状態の有効期限は無操作30分を初期設定とし、失効時は未保存入力を失った旨と再開入口を表示する。draftはセッション当たり最大10件、1回の札リストは最大48件・担当者は3件に制限する。上限到達時は破棄対象を選ばせ、入力を黙って削除しない。

### 6.2 段階と無効化

| 状態・操作 | サーバーの扱い |
|---|---|
| NEW→A_VALID | Aの札ID・重複・月別枚数を検証。正常ならBへ |
| A_VALID→B_VALID | AとBの重複・各月枚数を検証し、Cを算出 |
| B_VALID→C_CONFIRMED | 現改訂のCを確認。S05へ |
| C_CONFIRMED→SAVING | 最新改訂とC確認を照合し、最終検証を実行 |
| SAVING→SAVED | コミット成功後に保存済み結果へ。draftは結果参照専用にする |
| SAVING→UNKNOWN | 応答中断など。照会完了まで再送を止める |
| 保存失敗 | 入力・確認段階を保持して通知。DBはrollback |
| Aへ戻り、同じ内容で次へ | 並び順を正規化して比較し、B・Cを保持 |
| Aを変更して反映 | B/Cが存在すればD04。承認後にBを空にし、C・確認を無効化。取消なら変更前の入力へ戻る |
| Bを変更 | Cと全員確認を無効化し、再算出・再確認 |
| 履歴・個人成績の参照 | 選択を反映して起点を保持。戻ったとき同じdraftを表示 |

S03以降への直接アクセスは必要段階を検証し、未完了の入力画面へ案内する。編集中のA/B変更を保留したまま、古いC確認で確定することを禁止する。ブラウザの戻るによる古いフォームは改訂番号で検出する。JavaScriptでボタンを無効にするだけでは保証しない。

修正用draftは次回戦用draftから分離する。修正取消なら元の次回戦入力を維持する。修正成功で起点入力の回戦・担当者・基準状態が使えなくなる場合は、実行前のD04で破棄を確認し、成功後に最新状態から作り直す。修正に失敗したときは、修正入力と起点入力の双方を保持する。

## 7. 検証・計算・保存の流れ

### 7.1 検証の配置

| 検証 | ブラウザ | Java側の必須処理 |
|---|---|---|
| 人物名 | 空欄・文字数の案内 | 前後空白除去、Unicodeコードポイント1～255、NUL拒否。既存`validName`を正とする |
| 試合開始 | 3人・回戦数の選択支援 | 異なる有効な3ID、3/6/9/12を保存直前にも確認 |
| 札ID | マスタに対応するチェックボックス | 整数・既知ID・内部重複・人物間重複を拒否 |
| 同月枚数 | 1・3枚の月を示す。選択自体は可能 | A/Bの次へ、確定時に3人それぞれ0・2・4枚を確認 |
| Cの札 | 補集合を表示 | マスタから再生成。未知ID・重複を除去して正常扱いにしない |
| 完全割当 | 全員分の枚数を表示 | 3人・3枠・全48枚・重複なしを確認 |
| 保存対象 | 試合・回戦・担当者を表示 | 最小未登録番号または固定した修正対象、所属、基準状態をトランザクション内で確認 |
| 計算 | 結果表示のみ | Phase1の計算、札点264、得点総和0、個人別内訳・全成立役の照合 |

P2-V01～07に対応する。月別エラーは`seatNo`・担当者固定名・月・枚数・直し方を持つ構造化エラーとし、該当月にフォーカスできるようにする。マスタはDBの48枚を正とし、画面側の固定ID範囲だけで検証を済ませない。

### 7.2 保存シーケンス

```mermaid
sequenceDiagram
    participant B as ブラウザ S05
    participant W as Controller / WebGameFacade
    participant D as セッションdraft
    participant G as GameService
    participant S as SQLite
    B->>W: commit(draftId, revision, operationToken, CSRF)
    W->>D: 所有・段階・改訂・操作状態を確認
    W->>W: A/B検証・C再算出・RoundInput生成
    W->>G: guardedSaveRound(input, mode, baseSnapshot)
    G->>S: BEGIN IMMEDIATE
    G->>S: 最新状態取得・基準状態照合
    G->>G: Phase2最終検証・Phase1計算
    G->>S: 回戦・3結果・48札・全成立役・試合状態を保存
    G->>G: 保存内容・個人別得点・役を照合
    G->>S: COMMIT
    G-->>W: 保存済み結果
    W->>D: 操作完了を記録
    W-->>B: 303 結果のGETへ
```

既存`GameService.saveRound`は計算から`summary`照合までを同じ書込みトランザクションで行う。この境界を保持する。追加の最終検証とガードもこのトランザクション内に組み込む。Controllerで読み取り確認した後、無条件で既存メソッドを呼ぶだけの構成では競合を防げない。

## 8. SQLiteと集計設計

### 8.1 保存先

| テーブル | Phase2での用途 |
|---|---|
| `cards` | 48枚の月・名前・種別・札点・画像パス |
| `players` | 現在名・有効状態 |
| `games` | 予定回戦数・状態・開始日時 |
| `game_players` | 人物の所属枠と参加登録時の固定名。代打加入もここへ登録 |
| `rounds` | 確定した回戦番号。未確定入力では作らない |
| `round_results` | 各回戦の3人の実担当者・枠・得点 |
| `captured_cards` | 全48枚の割当 |
| `round_yaku_results` | 加算対象外も含む全成立役と`is_applied` |

新規は全行を一括保存、修正は対象回戦の結果と従属明細を全件入替え、削除は`rounds`の削除とCASCADE、試合状態の更新を一括実行する。失敗時は変更前へrollbackする。確定済みの旧版は追加保存しない。

### 8.2 人物一覧の通算平均

一覧用メソッドを`GameService`に追加し、同一読取りトランザクションで以下と同等のSQLを実行する。人物ごとの`personalStats`呼出しは避ける。

```sql
SELECT p.player_id, p.player_name, p.is_active,
       COALESCE(s.confirmed_count, 0) AS confirmed_count,
       COALESCE(s.total_score, 0) AS total_score,
       s.average_score
FROM players p
LEFT JOIN (
    SELECT player_id, COUNT(*) AS confirmed_count,
           SUM(round_score) AS total_score,
           AVG(round_score) AS average_score
    FROM round_results
    GROUP BY player_id
) s ON s.player_id = p.player_id
WHERE p.is_active = 1
ORDER BY p.player_id;
```

札明細・役明細をJOINしない。同じ得点の別回戦を数えるためDISTINCT集計を使わない。0件は平均nullのまま返し「未算出」、1件0点は「0.0点／回戦」とする。0枚・役0件でも`round_results`の1行を分母に含める。

画面表示は合計と件数から`BigDecimal`で小数第1位・`RoundingMode.HALF_UP`に丸める。負数の-1.25も-1.3とし、負のゼロは0.0へ整える。丸めた値を順位・他の集計へ使わない。

### 8.3 累計・順位・終了

`summary(gameId, null)`の枠別合計と競技順位を使用する。代打人物ごとに枠を増やさない。全予定番号が存在する場合だけ`COMPLETED`、削除で穴ができれば`IN_PROGRESS`へ戻す。次回戦は`MAX(round_no)+1`ではなく`Game.nextRoundNo`の最小未登録番号を使う。

S06～S08・S10・S13はDBから再取得する。更新後の平均・累計のキャッシュは持たない。既存の履歴読取りは取り札から再計算して保存得点・役と照合するため、不整合を正常な0点として表示しない。結果・入力ページは`Cache-Control: no-store`とし、古いページへ戻ったときも改訂・基準状態を確認する。

## 9. 二重送信・競合・結果不明への対応

### 9.1 操作トークンと新規保存

CSRFトークンと二重操作防止トークンは別にする。人物登録・試合開始・回戦確定・修正・削除・代打の実行には、サーバー発行の操作トークンを付ける。セッション内で`token → 対象・要求の指紋・処理状態・結果ID`を保持し、同一トークンの受付を直列化する。

- 同一トークン・同一内容の完了済み操作は結果参照へ案内し、処理を繰り返さない。
- 処理中なら追加実行しない。同一トークンで異なる内容なら409とする。
- 新規回戦はさらに既存の`rounds(game_id, round_no)`主キーと最小未登録番号チェックで防ぐ。
- 完了情報はセッション有効期間保持する。再起動後までの操作トークン履歴は保証しない。結果不明時は照会を経由する。

### 9.2 修正・削除・代打の競合ガード

現行の`saveRound(input, true)`は既存回戦を置換できるが、編集開始後の他操作による変更の検出はない。以下のガード付き呼出しを追加し、CLI用の既存シグネチャは維持する。

1. draft作成時に試合・予定数・確定番号一覧・所属・各回戦の担当者／札／保存得点／役を、同一読取りトランザクションで取得する。
2. ID・枠・札・役を安定順に正規化した状態を`baseSnapshot`としてサーバー側に保持する。必要な人物の有効状態、札マスタの内容も含める。比較には値の一致またはSHA-256指紋を用いる。
3. `BEGIN IMMEDIATE`取得後、同じ範囲を再取得し、基準と異なれば更新せず409にする。対象回戦の存在だけを確認して上書きしない。
4. 一致した場合に限って、入力・所属・新規加入者の有効状態を検証し、その接続で保存・修正・削除・代打登録を実行する。

最大12回戦のMVPでは試合全体を比較範囲とし、他回戦の変更でも再確認を求める。DBにversion列を追加しない代わりの保守的な設計である。Phase1のCLIから更新された場合も、Webの保存直前に差分を検出する。トランザクション外のJavaのロックだけに依存しない。

トランザクション処理の共通部分を`GameService`内の接続引数付き処理へ抽出し、ガード後に別接続・別トランザクションを開かない。Phase2の月別検証も同じ接続で取得したマスタを用いる。既存処理の外から`@Transactional`を付けるだけでは、現行の`DriverManager`接続はその管理下に入らないため採用しない。

### 9.3 保存状況照会

応答が中断した場合、ブラウザは確定ボタンを再び有効にせずUNKNOWNを表示し、同じdraftの保存状況を照会する。

| DB照会結果 | 復帰 |
|---|---|
| 対象回戦があり、担当者と全札が要求と同じ、保存得点・役も整合 | 保存済み結果へ進む。修正でも同様 |
| 新規対象がなく、基準状態・次回戦番号が変わっていない | 未保存と判断し、S05で再確認して再試行可能にする |
| 修正対象が変更前の基準状態と一致 | 未反映としてS05で再試行可能にする |
| 別内容の回戦がある／基準状態が変化 | 競合。上書きせず最新結果と編集し直す入口を表示 |
| 照会失敗・DB使用中 | UNKNOWNを維持し、照会を再試行。未保存と断定しない |

照会と再試行の間にも変更され得るため、再試行でもガードを再実行する。サーバー再起動やセッション失効で要求入力が失われた場合は、履歴で保存結果を確認してから再開する。試合開始・人物登録の結果不明時は同一セッションなら操作記録から照会し、記録も失われた場合は一覧から確認する。確認前の自動再作成はしない。

## 10. 次回戦の担当者・代打・再開・修正

### 10.1 担当者の復元

`game_players`は同じ枠に複数人物を持てる所属表であり、「現在の担当者」を保存していない。人物IDの大小や最後に取得した所属行で担当者を決めない。

- 開始直後は`startGame`へ渡したA/B/Cの3IDをdraftへ設定する。
- 次回戦へ進む場合は直前に確定した回戦の実担当者を基本候補にする。
- 再開時は対象の最小未登録番号より前で最も近い確定回戦の担当者を基本候補にする。第1回戦が欠ける等で直前回戦がない場合は、保存済み回戦の担当者を参考表示し、各枠の所属者から3人を確認・選択してから入力へ進む。
- 回戦0件なら所属者を表示する。各枠1人なら候補にし、複数所属者がいれば選択を求める。無効な人物を新たな代打候補として提示しない。
- 保存済み回戦の担当者は無効化後も履歴・修正時に保持可能とする。新規試合への選択、新しい代打・復帰の選択は有効人物に限る。既存担当者の継続と新しい候補選択を区別する。

未保存の予定担当者はセッション消失後に復元しない。再開時は必ず3枠と人物ID・固定名を確認できるようにする。

### 10.2 代打・復帰

S12で交代対象枠と有効人物を選ぶ。未所属か同じ枠の所属者だけを候補とし、他枠所属者は除外する。所属済みの同枠人物への復帰では固定名を更新しない。

実行時にD04で必要な札入力の破棄を確認し、最新の進行状況・基準状態を検証して`registerSubstitute`相当の登録を行う。コミット後だけdraftの予定担当者を切り替え、A/B/Cの札・確認状態を初期化する。失敗時は元の担当者と札を保持する。

登録済み所属はDBに残るが、当該回戦の実出場は確定保存時の`round_results`に初めて記録する。アプリ停止で予定選択を失った場合、加入済み人物が自動的に次回戦担当になったとは表示しない。

### 10.3 過去回戦の修正・削除

S11から`round(gameId, roundNo)`を読み、元担当者・A/B札を編集draftへ設定し、Cを再算出する。Phase1の過去データが同月枚数制約に合わない場合、履歴参照は可能とし、Phase2からの修正確定には全員の同月制約を要求して理由を示す。旧データを自動修復しない。

担当者の訂正候補は同じ枠の登録済み所属者とし、他枠移籍を拒否する。新しい人物を過去修正のために自動加入させない。全員分を再確認して同じ試合・回戦へ保存し、元の次回戦へ修正札を引き継がない。

削除はD05の対象試合・回戦と影響を明示し、第9章のガード後に実行する。削除後は履歴を再取得し、最小未登録番号と状態を更新する。終了試合でも修正・削除は可能。全回戦終了後の削除で入力が必要になった場合は、その番号の新規入力として再開する。

## 11. 画像・テンプレート・画面実装

### 11.1 画像の対応と配信

現行マスタの`image_path=cards/01.png`は実ファイル`img/cards/01.png`へ対応する。ビルド時に`img/cards`の使用画像をJAR内の`static/img/cards`へ取り込み、画面URLを`/img/`＋マスタの相対パス（例：`/img/cards/01.png`）とする。実行時の作業フォルダに依存しない。

- 札IDをループ番号やファイル名の推測で作らず、マスタに対応するURL・月・名前・IDを生成する。
- 配信は画像用パスだけとし、DB、SQL、プロジェクト全体を静的配信しない。マスタパスは許可した`cards/NN.png`形式・許可ファイルに制限する。
- ビルド／起動時に48件の画像対応を確認し、欠落があれば入力機能を有効にしない。札の絵とIDの一致はSTEP04の手動確認項目にも含める。
- ブラウザで画像エラーを検出した場合、月・名前・IDと再取得案内を表示し、当該入力の次へ・確定を止める。遅延読込中と読込失敗を区別する。
- `img/cards/README.txt`・`画像一覧と出典.csv`の作者・出典・CC BY-SA 4.0情報からクレジット表示を作る。CSVのArtist/Credit内のHTMLは無加工で画面へ挿入しない。
- 表示幅に応じた画像サイズ、縦横比、必要なら縮小した配信用画像を用意する。加工時は変更内容とライセンス表示を更新し、元画像を保持する。

### 11.2 HTML・JavaScriptの分担

`templates/fragments`へヘッダー・試合情報・エラー・札月グループ・4ボタン・得点表示をまとめる。札はラベル付きチェックボックスとして操作でき、JavaScriptからも`checked`状態を同期する。選択状態、無効理由、月別枚数、画像の代替テキストを文字で伝える。

CSSは320・360・390・768・1280 CSS pxで確認する。44×44px以上の操作領域、各月4列、4ボタン2列、長い名前の折返し、結果の縦配置を実装する。ダイアログの初期フォーカス・フォーカス復帰、キーボード操作、エラー要約への移動も用意する。

JavaScriptは小さいファイルに分け、外部CDNを必須にしない。無効時は札のフォーム送信とJava側検証を残しつつ、完全な操作性にはJavaScriptが必要である旨を案内する。得点結果はJavaから受け取り、ブラウザ側で別計算しない。

## 12. 起動・運用・セキュリティ

### 12.1 実行構成

MVPは1台のPCでWebサーバーとSQLiteを動かし、PCまたは同じ信頼できるLANのスマートフォンから利用する。DBはサーバーPCのローカルディスクに置き、スマートフォンへ配布したりネットワーク共有上で直接開いたりしない。Webアプリは単一インスタンスとする。

既定は`127.0.0.1:8080`で待受け、スマートフォン検証時だけ明示設定でLANから接続できるアドレスに変更する。認証なしのMVPでは、接続できる端末は共有データを操作できる。検証用の信頼できるネットワーク内で使用し、公開用認証・TLS・権限管理は別工程で設計する。

DBパスは必須設定`hanaawase.database-path`で受け取り、絶対パスへ正規化する。未指定・不存在・書込み不能・スキーマ不一致・マスタ不正は起動エラーとし、別の空DBへ切り替えない。起動時にDDLや初期化SQLを自動実行しない。

以下はSTEP05以降に実装する起動例であり、現時点で使用可能なコマンドを示すものではない。

```powershell
mvn --batch-mode --no-transfer-progress verify
java -jar target/hanaawase-1.0.0.jar --hanaawase.database-path=C:/project/hanaawase/db/hanafuda_cards.db
```

CLIも維持する。実行可能JAR化後のCLI起動方法は`run.ps1`等のクラスパス解決をMaven依存関係に対応させて整える。SQLリソースと画像はパッケージに取り込む一方、実データDBはJARに含めない。新規DB作成は既存の明示的な初期化操作とし、既存DBの上書きを禁止する。

バックアップはアプリ・CLIを停止してSQLiteの整合性が保たれた状態で取得する。テストでは専用一時DBを使い、実DBへ試験データを書き込まない。

### 12.2 共通の保護・エラー

- 変更系はPOSTとCSRF検証を必須にし、GETで登録・削除・代打を実行しない。
- CookieはHttpOnly・SameSite=Laxを基本とする。HTTPS運用時はSecureを有効にする。セッションID・CSRF・操作トークンをURLやログへ出さない。
- 人物名はThymeleafのエスケープ付き表示を使う。SQLは既存同様にパラメータ化する。
- フォームのバインド先を専用DTOに限定し、`replace`・保存得点・任意ファイルパスなどを直接バインドしない。
- DBロックは既存の5秒待機後に一時失敗として通知。自動的な更新再送は行わず、入力を保持して状態照会・再試行へ案内する。
- ログは操作種別・試合／回戦・結果・照合用ID・例外をサーバー側に記録する。利用者には日本語の理由と復帰操作を示す。
- 履歴不整合は参照エラーとして対象を明示する。画面を開いただけでDBを修復・削除しない。

## 13. ビルド・CI・検証設計

### 13.1 Mavenと既存検証の接続

現行POMにはSpring Boot・JUnitがなく、現行の`mvn verify`だけでは独自の`*Verification`クラスは実行されない。現在のCIはその後の`build.ps1 -Verify`で既存検証を実施している。この違いを維持管理の前提にする。

STEP05でMavenを依存関係と実行の基準に統一し、以下を行う。

1. SurefireでJUnit単体テスト、必要ならFailsafeで結合テストを実行する。対象クラス名を明示し、テスト0件を見逃さない。
2. 既存の`ScoringVerification`・`ScoringContractVerification`・`PersistenceVerification`を呼ぶJUnitブリッジと、PowerShellで生成していたfixtureの同等な準備処理を用意する。
3. Phase1の期待値・検証件数・異常時の終了を維持し、Maven経由でも全検証が実行されたことを件数で確認する。
4. `build.ps1`・`run.ps1`・`dependencies.ps1`は新しい依存関係に合わせる。現状の固定JAR一覧のままでSpring依存の追加後に全ソースをjavacすることはできない。
5. 移行中は既存のCI検証を残す。Mavenで同等の全検証が動くことを確認してから重複実行を整理する。

### 13.2 テストの層

| 層 | 確認内容 |
|---|---|
| Phase1回帰 | 16役・4例外・48枚・得点総和0・固定名・既存保存／修正／削除／成績。既存データは変更しない |
| Phase2単体 | 月別0/2/4、1/3拒否、0枚・48枚、C補集合、順序によらない比較、A変更時のB破棄、丸め |
| SQLite結合 | 一覧平均、途中失敗rollback、状態更新、修正の旧結果保持、CASCADE、ガード・別接続競合 |
| MVC結合 | 画面表示、入力エラー、PRG、CSRF、draft所有・期限・改訂、二重操作、保存状況照会 |
| ブラウザ自動 | 通常の通し操作、画像欠落、戻る、4ボタン、結果不明、画面幅。STEP04でPlaywright等の実行環境を固定 |
| 実機・実戦 | タッチ・表示・LAN接続、実戦取り札と独立した手計算、3回戦通し・12回戦・全終了分岐、修正・代打・復帰 |

GitHub Actionsはpush・pull_request・手動実行を継承する。Java 21、Mavenキャッシュ、最小権限、使い捨てDBを維持し、`mvn verify`、画像対応確認、ブラウザテストを実行する。失敗時のテストレポート・画面キャプチャを成果物として残す。既存の`node samples/verify-data.mjs`・`node db/verify-schema.mjs`も専用データで確認する。ブラウザ依存を追加する場合はNodeと依存ロックファイルを固定する。

### 13.3 対応環境と性能の確認基準

開発・サーバーの基準はWindows 11／JDK 21、CIは既存のUbuntu環境とする。PCブラウザはChrome・Edge、スマートフォンはiOS SafariとAndroid Chromeを検証対象とする。STEP04で利用できる実機の機種・OS・ブラウザの具体的バージョンを選び、開始時点の安定版を記録する。未検証の版を対応済みと記載しない。

性能目標は、1サーバー・1試合入力者・同一LAN、48画像読込後を基本条件として、札選択の表示反映100ms以内、通常の画面遷移・計算保存2秒以内を初期目標とする。初回画像読込は別計測し、同一LAN・キャッシュなしで5秒以内を目標にする。各操作を20回測り95パーセンタイルと最大値を記録する。DB競合の最大5秒待機は通常時の目標と分けて確認する。

STEP04でDB規模（少なくとも100試合・最大12回戦相当の専用データ）、画像サイズ、端末、ネットワーク条件を固定し、STEP10で測定する。未達時は画像縮小・読込み・一覧／履歴照会を見直す。自動テストのみで実機の操作性・実戦の受け入れ完了とはしない。

## 14. 実装配置と後続工程

予定する追加先は以下とする。既存`scoring`・`io`・`persistence`を保ち、Web依存を計算層へ持ち込まない。

```text
src/main/java/jp/hanaawase/
  Main.java                         # 既存CLI
  scoring/                          # 既存計算
  io/                               # 既存CSV・JSON入力
  persistence/                      # 既存保存＋一覧平均・原子的ガード追加
  web/
    WebApplication.java
    config/                         # Bean・セキュリティ・設定
    controller/                     # 画面受付
    application/                    # facade・draft・変換・検証
    model/                          # フォーム・ViewModel・エラー
src/main/resources/
  application.properties
  templates/                        # S01～S13・ダイアログ・fragments
  static/css/
  static/js/
# img/cardsの配信画像・クレジットはMavenでJARのstatic配下へ取り込む
src/test/java/jp/hanaawase/
  scoring/                          # 既存検証を維持
  persistence/                      # 既存検証＋追加結合
  web/                              # 単体・MVC・ブリッジ
```

| STEP | 実装・検証する内容 | 引継ぎ条件 |
|---|---|---|
| 04 | `phase2-test-cases.md`、実機・ブラウザ版・fixture・計測条件を具体化 | 本書の異常系、P2-T01～35の入力と期待結果を用意 |
| 05 | Boot・MVC・Thymeleaf、DB設定、画像配信、セキュリティ、Maven・CI | CLI回帰とWeb起動、JAR内画像、テスト実行件数を確認 |
| 06 | 人物管理・一括平均・試合開始 | 固定名・論理削除・トランザクション・二重開始を確認 |
| 07 | draft・A/B・C・確認、戻る・無効化 | 月別検証・破棄取消・改訂管理を確認 |
| 08 | guarded保存・結果・結果不明照会 | Phase1得点一致、rollback・二重送信・競合を確認 |
| 09 | 累計・最終・履歴・再開・修正・削除・代打 | 担当者と枠、過去／未確定データの分離を確認 |
| 10 | 実機・実戦・性能・総合テスト | 手計算・画面・DB一致と不具合再確認を記録 |

### 14.1 要件との対応

| 要件・受け入れ条件 | 主な設計箇所 |
|---|---|
| P2-F01～03、P2-T01～08 | 第4・5・8章：人物管理・平均・開始 |
| P2-F04～07、P2-T09～16 | 第5～7章：入力・同月検証・C・確認 |
| P2-F08、P2-T17～19 | 第4・7～9章：計算・結果・保存保証 |
| P2-F09～10、P2-T20～22 | 第8・10章：枠別累計・次回戦・終了 |
| P2-F11、P2-T23・25～30 | 第5・6・9・10章：4ボタン・修正・再開・代打・破棄保護 |
| P2-T24、P2-N01～04、P2-T31～32 | 第11～13章：画像・スマートフォン・操作・エラー |
| P2-N05～07、P2-T33～35 | 第7～9・12・13章：信頼性・性能・CI・実機／実戦 |

### 14.2 STEP03の完了確認

- [x] 指定技術から構成を検討し、採用方針とバージョン確定方法を記載した。
- [x] Phase1の実在するクラス・メソッドと、追加が必要な接続処理を区別した。
- [x] 画面・HTTP・入力変換・状態・戻り先・画像配信を定義した。
- [x] DB8テーブルを維持し、一括平均・トランザクション・競合・結果不明の扱いを定義した。
- [x] 所属登録と予定担当者・実担当記録を分け、再開・修正・削除・代打の整合性を定義した。
- [x] Maven／CIの現状との差分と、STEP04以降の検証・実装への引継ぎを記載した。

本チェックは設計文書の記載確認であり、Web機能の実装完了、採用版の互換性検証、実機・実戦テストの合格を示すものではない。
