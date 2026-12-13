# Phase2 STEP08-A 成果報告

2026-12-13（JST）。対象は `main 4e52da8` ＋引継ぎ済みSTEP07-C差分＋今回の08-A差分。

## 1. 目的・範囲

S05までに確認したNEWの担当者と札を、SQLite書込みトランザクション内で再検証し、Phase1の計算結果を一括保存する内部処理を実装した。S05は引き続き未保存で、確定・計算ボタンは無効。保存POST・画面遷移・draftの変更は含めない。

## 2. 実装概要

1. `NewRoundSave.save` はNEWだけを受ける。呼出し側が渡す接続で `GameService.saveNewRound` が既存の `GameSnapshot.fingerprint` を照合する。試合、所属・固定名・人物の有効状態、全確定回戦、個人別得点、割当、役明細、札マスタの範囲・順序・SHA-256生成方法は変更していない。差異を新しい基準として取り込まない。
2. 試合の存在、IN_PROGRESS、予定数、全番号から算出した最小未登録番号、所属者の実在を確認。同枠の既存所属者に一律の有効条件を課さない。`CardInputService.assigned` で3人と枠を照合し、同じ接続で取得したマスタを `CardSelection.confirmedRound` に渡す。担当確認済み・C_CONFIRMED・確認改訂一致・両保留nullを要求。空の保留も拒否。A/Bの未知・重複・月別奇数を検出し、補集合Cと全48枚を確認して枠順の `RoundInput` に変換する。C申告・得点・S05表示値を受け取る引数はない。
3. CLIの `saveRound(RoundInput, boolean)` とWeb用処理は、接続・試合・マスタ・入力・置換指定を受ける非公開の `saveRound` を共有する。Web新規は常に置換なし。既存の `RoundCalculator.calculate` を使い、回戦、結果3人、取り札48枚、除外を含む全成立役を保存し、全予定番号がそろった時だけCOMPLETEDにする。
4. `summary` → `round` が保存札から再計算し、個人別の枠・札点・役点・回戦得点、役コード・名前・点数・適用有無を照合する。さらに対象回戦の読戻し結果と保存前の計算結果、各担当者の札IDを直接比較する。これにより、再計算値が変わらない同等札の入替えも検出する。
5. 接続の取得・BEGIN IMMEDIATE・COMMIT観測・rollback・接続終了は既存の `JdbcUpdateTransaction` が担当する。内部保存は接続を開閉せず、トランザクションを終了しない。CLIでは従来の `SqliteDatabase.transaction` が境界を所有する。8テーブル・user_version=1、採用ルール、得点式、依存関係は不変。

## 3. 変更ファイル

- `src/main/java/jp/hanaawase/` の `persistence/GameService.java`、`web/application/NewRoundSave.java`（新規）、`web/application/CardInputService.java`（所属照合の共有）。
- `src/test/java/jp/hanaawase/web/application/` に `RoundSaveFixture.java`、`NewRoundSaveTest.java`、`NewRoundRejectionTest.java`、`NewRoundRollbackTest.java` を追加。`CardCandidateExchangeTest.java` の配分生成と固定期待値を共有し、従来の206件を維持。`scripts/ubuntu-suites.txt` に新規3クラスを追加。
- 採用ルール文書の工程表、[設計4・14章](phase2-design.md)、[テストケース7章](phase2-test-cases.md)、本報告、[最新状態](phase2-current-status.md)。工程をA→B→Cに分け、機能仕様と受け入れ条件は維持した。削除なし。

## 4. 受け入れ条件・ケース対応

下表はDB内部の検証範囲。POST・画面・操作結果にまたがるケースの残りは第7～8節に示す。

| ケース・条件 | 検証内容 |
|---|---|
| P2-C13～14、16～17、P2-V01～07 | QのA/B/Cは札点88/83/93、役点90/0/40、得点140/−135/−5。SQL実測で回戦1・結果3・札48・役5、札点264・得点0。Aは赤短・表菅原・藤島、Bはなし、Cは桐島・雨島。既存のround、summary、personalStatsで再取得。SPLITはCが0枚 |
| P2-C14-01、17-01、70-01/02 | ALL-A/B/Cは全札担当が札点264、役点470、得点1116、残りは各0枚・−558。全16役中11加算、四光・六短・表菅原・花見で一杯・月見で一杯は成立しても非加算。4除外条件を維持。11候補群の枠間分割・藤島／桐島を含むNEW計102通りで独立した固定期待値と保存IDを照合 |
| P2-T01～03、17・20～22・61・62のDB部分 | 3/6/9/12の全予定数、12回連続保存、親枠、欠番ありと最終欠番解消、同枠の無効化済み所属者、代打時の枠累計と実担当者別の出場回数・複数試合平均を確認 |
| P2-C12・15～16・71・73～76の保存前条件 | EDIT、担当未確認、段階違い、確認なし・旧改訂、A/Bの空／非空保留、未知・内部重複・人物間重複・47枚で月別奇数などを拒否。Cは入力項目を持たず未選択分を再生成する。型・欠落フィールド等の保存HTTP要求は08-B |
| 設計9.2、P2-T18・29・53のDB部分 | 試合なし、番号・予定数・担当・枠・所属違い、完了済み、重複保存を拒否。試合属性、固定名、所属追加、有効状態、他回戦の得点・同等札ID・役、マスタの各変化で競合。最新指紋でも不正な札マスタは拒否 |
| P2-C19-01、P2-V07 | 第3回戦Qの回戦行、2人目の結果、札27、表菅原、COMPLETED更新の直後に各々一時トリガーで失敗させ、前2回戦と試合状態を維持。得点総和0のままの誤配点、除外フラグ・役名改変、同等札3↔4の入替えも検算で失敗 |
| 接続境界・CLI | 同一接続だけで有効なTEMPトリガー、TX内の未コミットのマスタ変更検出、検算直後に同一接続で1回戦・別読取り接続で0回戦を確認して外側からrollback。Webで拒否される月別奇数の1/47/0枚を、人物順を変えて従来のPhase1入口から保存・再読取り |

拒否・障害試験では原因をテスト内で捕捉して再送出し、OperationStoreのROLLED_BACKと照会結果、結果反映なし、接続残数0、試行前後の専用DBファイル全バイト一致を確認した。試験用の確認フォームで共通更新制御を駆動しており、実際のDRAFTフォームの最新性や解放はこの試験の対象外。

## 5. 最終検証・証拠保存先

Windows、JDK 21.0.13.1、Maven 3.9.11オフライン。以下は `build/phase2-verification/runs/` 配下。各回の入力は `source.sha256`、時刻は `environment.log`、実行内容は `commands.log` に記録。重複実行分は合算しない。

- 着手時Checkは前工程の `20261213-101032-514-All` がPASS・入力一致。着手前Allは省略。
- `20261213-114805-058-Focus` は新規3クラスとCardSelectionTest・CardCandidateExchangeTestの365件合格。所属の追加検証前。
- `20261213-115122-881-Focus` は孤立所属の検出と無効化済み・出場0件の同枠所属者の初出場を追加後、NewRoundRejectionTestとNewRoundSaveTestの129件合格。
- 最終 `20261213-115359-569-All` は11:53:59～12:55:37、終了コード0、`status.txt` はPASS。終了後のCheckもPASS・same inputs=True。検証専用Java・Chromiumと共通検証ロックの残存なし。

| 区分 | 結果 | 同ディレクトリの証拠 |
|---|---|---|
| Maven通常・CIレポート検査 | 39スイート1,037件合格、失敗・エラー・スキップ0。新規141件は正常114・拒否15・障害注入等12 | `surefire-summary.log`、`surefire-reports/TEST-jp.hanaawase.web.application.NewRound*.xml` |
| 配布・CIレポート検査 | 4スイート9件合格、失敗・エラー・スキップ0。Playwright 1.58.0／Chromium 145.0.7632.6の2件を含む。外部要求0。既存の画面経路で試合7件・回戦と全明細0件 | `failsafe-summary.log`、`failsafe-reports/`、`distribution-reports/browser-round-counts.txt`、`browser-network.txt` |
| Phase1単独 | 62＋7,778＋164＝8,004件合格。CLI別プロセス、同時二重登録、rollback、破損検出を含む | `phase1.log` |
| Node 22.22.0 | データ・スキーマの2本が終了コード0 | `node.log` |

## 6. 実利用データ保全

新規DB試験は `build/tmp/junit` 以下のJUnit専用領域に試験単位のDB・homeを作り、LifecycleProcessLock、DatabaseProcessLock、DatabaseVerifier、ValidatedDatabaseを使用した。障害注入は試験接続内だけで行った。実利用DB・実利用home・バックアップ、開発起動スクリプトは使用せず、ロックの強制削除・環境設定の恒久変更なし。

## 7. 問題・未実施

既存の保存後再計算だけでは同点になる札IDの入替えを検出できないため、第2節の直接比較を追加した。また、指紋に使う内部結合からは人物のない所属行が落ちる。指紋仕様を変えず、同一TXで実在人物と結合した所属件数を確認するようにした。

正式ReadinessGuard・CSRF・所有・SAVE_NEW用DRAFTフォーム・保存POSTの結合、異常時の入力保護と再送は08-B。S06の表示・表示失敗と実ブラウザでの保存操作は08-C。SAVE_EDIT、修正・削除、起点NEWのnextBaseSnapshotはSTEP09。Ubuntu・リモートActions、実物札・実戦・最終配布の判定は今回未実施。

## 8. 08-Bへの受渡し

- `jp.hanaawase.web.application.NewRoundSave.save(Connection connection, InputModels.DraftView draft)` はパッケージ内の同期処理。引数は既存TXの接続と共通受付直前の最新NEW。返す `GameModels.Summary` は検算済みだが、この時点でCOMMITは未確定。対象は `draft.data().gameId()/roundNo()` で特定する。欠番補充では最後の行が今回の保存対象とは限らない。
- Spring SecurityのCSRF前段検証後、正式 `ReadinessGuard.withUpdateDatabase` のValidatedDatabaseと `RoundDraftService.updateDatabase` を使用する。現行DRAFTに専用SAVE_NEWトークンを発行。直近同一再送の判定を共通処理に任せ、初回の所有・bootId・世代・対象・draftId・revision・状態照合後、`DatabaseUpdate.admission` でロック下の `DraftStore.newView()` を確認し同期要求内だけで保持する。共通受付後は改訂が進む。古いGETのView、受付後の改訂を使った確認の置換、表示用得点やCの送信値を使わない。
- `new JdbcUpdateTransaction(service.coordinator(), db)` と `DatabaseUpdate<Summary>.work` に相当するコールバック `c -> NewRoundSave.save(c, admittedDraft)` を組み合わせる。永続化側は `GameService.saveNewRound(Connection, long gameId, int roundNo, int totalRounds, String baseFingerprint, BiFunction<Game, CardMaster, RoundInput>)`。自己接続版を呼ばない。
- 基準・対象競合は `ConcurrentModificationException` から `UpdateRejectedException(STALE)` に変換。モード・確認の不一致もSTALE、所属不一致はPARTICIPANTS_REQUIRED（いずれも409）。札不正等はIllegalArgumentException、保存検算・状態不整合はIllegalStateException、SQL失敗はSQLException。共通TXは例外を結果状態に変換する。409等の案内に必要な理由はwork内で要求ごとに保持して必ず再送出し、終了状態を優先する。E08では最新の保存済み回戦と次番号を確認し、入力を自動流用しない。
- COMMIT観測・接続終了後、結果IDと戻り先だけを記録し、`reflect` で `DraftStore.releaseSaved(update, draft.id())`、公開、ロック解放の順を守る。Summaryや入力を操作記録へ残さない。実行前拒否とrollback確認を区別し、後者は入力・旧基準を保持。新フォーム・新トークンで最新状態を検証してから明示再試行。UNKNOWN・反映失敗は全更新停止と再起動案内。

## 9. 完了判定

**STEP08-A完了。** 条件1～6は固定期待値・保存前検証・同一接続と可視性・全件読戻し・競合拒否・障害後のDB一致で確認した。条件7は最終All、条件8は第8節に対応する。担当範囲に未解決の重大な問題はない。08-B・08-C・STEP09は未着手。
