# Phase2 STEP08　得点計算・回戦保存・結果表示

## 1. 目的・範囲

STEP07で確認した3人の取り札から、正式な更新受付、得点計算、1回戦の保存、保存済み結果の再表示までを完成させる。対象はNEW。画面からは試合開始後の第1回戦を保存できる。新しい試合を自動開始したり、次の回戦の入力を勝手に作成したりしない。

| 工程 | 実装と担当範囲 |
|---|---|
| [08-A](phase2-step08-a-results.md) | サーバー側の確認済み札と試合全体の再検証、Phase1の計算・保存本体の共有、同一TXでの検算とrollback |
| [08-B](phase2-step08-b-results.md) | 正式なSAVE_NEW受付、排他と直近結果、成功後の解放、失敗時の入力保護、手動照会 |
| [08-C](phase2-step08-c-results.md) | S05の送信・異常時の案内、S06のDB読取りと内訳、S01通算平均、配布JAR・再起動・表示検証 |

## 2. 実装概要

### 保存と計算

共通受付直前の最新NEWを使い、担当確認済み、C_CONFIRMED、確認revision一致、A・Bの保留がともにnullであることを確認する。空リストの保留も保存不可。BEGIN IMMEDIATE後、同一Connectionで試合の有無・進行状態・予定数・最小未登録番号、所属と枠、試合全体の `GameSnapshot.fingerprint` を照合。既存の正規化と比較範囲を維持し、他回戦、札・役・得点、必要な人物の状態、札マスタの変化も拒否する。既存所属者の無効化に関する同枠の例外を維持した。

最新札マスタと `CardSelection.confirmedRound` で全48ID、重複・欠落、各人各月の0/2/4枚、C補集合を再検証し、枠順と実担当者IDでRoundInputを作る。Phase1のRoundCalculatorが16役・4除外条件と既存の得点式を適用する。CLIの公開シグネチャ、JSON契約、月別奇数を含む従来の計算・保存は維持した。

回戦1件・実担当者別結果3件・札48件・成立役全件（除外も含む）と試合状態を同じ書込みTXで処理。担当者別、札ID別、成立役・所定点・加算区分別に読み戻して検算する。Qは役5件、札点計264、得点計0。全札集中時は16役中11加算・5除外。途中失敗や検算不一致では全体をrollback。既存8テーブル・user_version=1のまま。新しい列・計算エンジン・依存関係なし。

### 結果の管理

- S05が表示した版に限るSAVE_NEW専用トークンとCSRFを使用。サーバーで所有・期限・世代・改訂・対象・確認状態を再確認し、処理中は後続更新を拒否。直近の同一成功要求は保存済み結果だけを案内する。
- COMMIT観測・接続終了 → 操作記録確定 → 対象draft解放 → 公開 → ロック解放後に303でS06へ。再読込は読取り専用。加算対象外役、0枚・役なし、正負・0点、親、次番号と未確認の親枠を表示する。
- 実行前拒否、入力不正、競合、処理中、rollback確定、保存成功、表示失敗を区別する。rollbackでは入力と旧基準を保持し、最新フォームを再検証して明示的に再試行。結果表示だけの失敗はGETで再取得する。
- COMMIT成否・記録確定が不明ならUNKNOWN。記録確定後の反映失敗はCOMMITTEDと更新停止を併記。どちらも全更新・取消・所有切替えを停止し、手動照会と同一DBでの再起動へ案内。記録確認不能を未保存と扱わず、自動再送・自動照会・反映だけの再試行を行わない。

## 3. 主な変更ファイル

- 保存と制御は `persistence/GameService.java`、`web/application/` のNewRoundSave、RoundCommitService、RoundDraftService、CardInputService、UpdateCoordinator、SecurityConfigとReadinessGuard。
- WebはCardInputController、RoundCommitController、OperationStatusController、GameSetupController、card-review.html、saved-round.html、operation-status.html、error.html、setup.html、startup.html、card-input.js、common.css。
- 検証はNewRoundSaveTest、NewRoundRejectionTest、NewRoundRollbackTest、RoundCommitServiceTest、RoundCommitFailureTest、RoundCommitMvcTest、SavedRoundMvcTest、配布3試験クラス、`scripts/ubuntu-suites.txt`、`scripts/verify-ci-reports.ps1`。各工程の詳細は第1節のリンク先に記載。
- 開発工程表・設計・テスト工程対応、README、利用ガイド、成果報告・[最新状態](phase2-current-status.md)。承認済み機能仕様・受け入れ条件に変更なし。

## 4. 受け入れ条件と試験の対応

[設計14.5](phase2-design.md)と[テストケース](phase2-test-cases.md)に基づくSTEP08の担当部分。後続工程を含む条件は今回の確認範囲を明記した。

| 条件 | STEP08の確認と根拠 |
|---|---|
| P2-T01～04 | Qの実担当者別S01平均、5試合後の最新値、代打の分母、未算出と0点。PlayerSummariesTest、08-A、配布ブラウザ |
| T12～16、70～76 | 確認・月別・重複・保留・C再生成、11同等札候補群の枠間交換に関するNEW 102通りの保存とS06。A/B訂正後の再確認、旧確認・旧版拒否。CardCandidateExchangeTest、NewRound系、SavedRoundMvcTest、配布ブラウザ |
| T17～19 | Q、各枠48枚、0枚、0点・負点、全役・除外役。二重送信、12回の個別保存、明細・検算・状態更新の障害で保存前後のDBバイト一致。08-A第4節、08-B第4節、08-C第4節 |
| T20～22、25～29、61 | 枠別集計と実担当者の区別、3/6/9/12回戦の完了、欠番と固定親、代打の固定名、EDITと起点NEWの分離。Phase1回帰、NewRoundSaveTest、SavedRoundMvcTest。累計・履歴・修正の正式Web操作はSTEP09 |
| T30～32、48～54、63～69 | HTTP・CSRF、期限、確定前後の同時要求と取消、記録、入力保持、照会・停止。接続終了後の障害注入、表示のみの失敗、応答遮断と手動確認。RoundCommit系、共通制御回帰、実ブラウザ |
| T33～39、41 | S00～S06、隔離した複数のhome・DB、オフライン配布、再起動後の5件一致。別PC、実戦、独立した手計算はSTEP10 |
| T42～47、55～58 | STEP05-5旧JARの保存回戦を更新後にS06で参照。異常DBの業務画面拒否、専用復元先の正式登録後の参照、Web中のCLI更新拒否、別JVM・終了ロック。配布試験と既存回帰。手動取得・第4回戦との差は[05-5の既存検証](phase2-step05-5-results.md)を参照 |

## 5. 検証結果・証拠

Windows、各工程のオフラインAll。証拠は `build/phase2-verification/runs/` 配下。過去2回の件数は各工程時点の記録であり、今回の件数に足さない。

| 工程 | 実行ID | Maven通常の合格／実行 | 配布の合格／実行 | 失敗・エラー・スキップ | Phase1単独 | Node |
|---|---|---:|---:|---|---|---|
| 08-A | 20261213-115359-569-All | 1,037／1,037 | 9／9 | 各0 | 8,004合格 | 2本合格 |
| 08-B | 20261213-160604-619-All | 1,067／1,067 | 10／10 | 各0 | 8,004合格 | 2本合格 |
| 08-C・最終 | 20261213-223409-620-All | 1,182／1,182 | 11／11 | 各0 | 8,004合格 | 2本合格 |

最終Allは2026-12-13 22:34～23:41（JST）、`main 3cce583` ＋08-C差分。Windowsの通常・配布CIレポート検査とも合格。終了後CheckでPASS・同一入力。Java Playwright 1.58.0／Chromium 145.0.7632.6の4件を配布11件に含む。配布JARのS00～S06で5試合を保存し、同じDBで再起動した後も全件一致。インストール済みChrome・Edgeの別検証で4画面幅と200%拡大、長い固定名、Enter操作を確認した。各ログ、画像とCI対象の扱いは[08-C第5節](phase2-step08-c-results.md#5-検証と証拠保存先)を参照。

## 6. 実利用データ保全

検証用のDB・home・一時領域・試験用バックアップはプロジェクト内に分離。実利用データと通常開発起動を使用せず、ロックの強制削除・環境の恒久変更・commit・push・resetなし。ログ・画像・隔離先は各分割報告第5～6節に記録。

## 7. 問題・未検証

08-Aで同等な札IDのすり替えと孤立所属の検出を補強。08-Bで結果読取り失敗と対象なしを区別。08-Cの試験中断・ブラウザ試験の修正は[08-C第5～7節](phase2-step08-c-results.md)を参照。UbuntuとリモートActionsは今回未実施。正式な次回戦以降のWeb操作はSTEP09、全76条件の最終判定、別PC・実物札・実戦・独立手計算・最終配布・性能測定はSTEP10で行う。

## 8. STEP09への受渡し

1. **NEWの受付**　S05と同じ `FormStore.Form`（Kind.DRAFT）に `RoundCommitService.issue(caller, db, form)` でIssuedを発行する。POSTは `bootId, generation, revision, gameId, roundNo, operationToken, inquiryId` 各1個とCSRF。正式 `ReadinessGuard.withUpdateDatabase` 下の `commit(caller, db, form, token, inquiryId)` が `OperationStore.Status` を返す。対象はROUNDの `gameId:roundNo`、正常遷移先はS06。照会は `GET /operations/{id}/status` と `/recovery`。所有者の処理中・直近記録だけを参照する。
2. **接続と結果**　`RoundDraftService.updateDatabase` と `DatabaseUpdate<Summary>` を使う。受付直前のロック下で最新draftを特定し `JdbcUpdateTransaction` が渡すConnectionを `NewRoundSave.save(c,draft)` に渡す。内部の `GameService.saveNewRound(c,gameId,roundNo,totalRounds,baseFingerprint,confirmedInput)` はNEW専用。Summaryはコミット前の一時結果。操作記録に残す業務結果はIDとReturnContextのみ。対象番号をSummaryの末尾から推定しない。
3. **参照・次回戦**　`GameService.game(c,id)` の `nextRoundNo()` が最小未登録番号。欠番があればIN_PROGRESS、全番号確定時だけCOMPLETED・次番号null。次の明示操作は対象と基準を最新DBで確認し、`DraftStore.createNew` または承認済み置換経路でNEWを作る。担当候補は対象より前の最大確定番号の実担当者を基準とし、設計10章に沿って確認。親は `Game.nextDealer()` の固定枠。参照には同じ読取りTXの `GameService.round(c,game,no)` と `RoundView.dealer()` を使う。
4. **編集・削除**　SAVE_EDITは別アクション・別トークンにする。対象の存在、EDITと起点の改訂・基準、D04の同意と実影響を照合。接続引数付きの修正入口からGameService内の既存 `saveRound(c,game,master,input,true)` を使い、Phase1計算・検算を共有する。削除・代打も必要な既存処理をConnection引数付きに抽出する。自己接続版のラップ、内部commit、基準の自動更新は行わない。
5. **起点の保護**　`DraftStore.createEdit` が保持する起点のDraftRefと旧基準を照合する。継続可能な同一試合の起点だけ、更新と同じTXで `GameSnapshot.fingerprint` によりnextBaseSnapshotを取得・検証し、失敗時は全体をrollback。COMMIT観測・接続終了・記録確定後、同じ更新ロック内で `applyNextBase` を使い、札・担当者を保護して改訂と確認状態を整合させる。対象変更や継続不可ならD04同意後の成功時だけ破棄し、別試合には触れない。保存したEDITは `releaseSaved` で解放。UNKNOWN・反映失敗時の停止を維持する。
6. **集計**　履歴・累計・順位に `Summary.rounds/standings/changes/winningSeats`、`RoundPlayer`、`SeatChange`、個人に `playerSummaries(c,activeOnly)` と `PersonalStats`、`RoleCount`、`RoleHistory` が使える。枠はseat_no、個人はplayer_idで集計し、過去表示にはnameAtGameを使う。S07～S13と再開・復旧時の画面リンクはSTEP09で接続する。

## 9. 完了判定

**STEP08完了。STEP09へ進める。** 完了条件1～5はS05からの実保存・Phase1との一致・同一TX・再検証・二重保存防止、6～8は操作記録・対象解放・入力保持と停止試験、9～10はS06の内訳・再読込・再起動で確認した。11～12は最終Allと検証環境の解放・データ保全、13～14は分割報告・総括・最新状態と第8節に対応する。STEP08の担当範囲に未解決の重大な問題はない。STEP09の実装には着手していない。
