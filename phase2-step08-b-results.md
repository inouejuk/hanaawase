# Phase2 STEP08-B 成果報告

2026-12-13（JST）。対象は `main f496cde` に今回の差分を加えたもの。仕様は要件、画面設計5.5・E07～09、システム設計5.2・6.1.1～6.2・7.2・9章、テストケース第4・6・7章を参照。

## 1. 目的・範囲

確認済みNEWの保存を既存の共通制御に接続した。通常のS05は引き続き確定・計算ボタンが無効で、保存フォームを出さない。専用fixtureがフォーム発行を呼び、実際の保存POSTを検証した。303の行き先には、保存済み回戦の番号・担当者別得点だけを確認できる読取りGETを置いた。

## 2. 保存処理の順序

1. Spring SecurityのHost・OriginとCSRF検証、正式READY、URL・フォーム型・項目の検査を経て、`ReadinessGuard.withUpdateDatabase` のValidatedDatabaseを使う。操作所有者はHTTPセッションから取得する。
2. `RoundDraftService.updateDatabase` はUpdateCoordinatorのtryLockで後続要求を拒否する。所有・期限等を確認し、OperationStoreの直近COMMITTEDと照合する。同一の操作トークン・操作種別・フォーム（対象、ID、bootId、世代、元改訂を含む）・要求指紋なら、draft検索より先に結果だけを返す。発行済み照会IDがフォーム以外の要求内容で、正規化したUUIDのSHA-256を照合する。
3. 初回は現在のDRAFT、SAVE_NEW、対象、改訂、世代、未受付トークン、EDIT不在を確認。admissionで照会IDとトークンの組を検証し、ロック下の最新NEWで担当確認・C_CONFIRMED・confirmedRevision一致・A/B双方の保留なしを確認する。受付直前の不変DraftViewを同期要求内だけで使う。
4. 受付で世代・対象改訂を進め、トークンを消費してIN_PROGRESSを公開。JdbcUpdateTransactionのBEGIN IMMEDIATE内で `NewRoundSave.save(connection, admittedDraft)` を呼ぶ。試合全体の基準・最小未登録番号・所属・札の再検証からPhase1計算、一括保存、個人別検算まで08-Aの同一接続・同一TXを維持した。
5. COMMIT観測・接続終了の確認後、OperationStoreにCOMMITTED、結果ID `試合ID:回戦番号`、S06の戻り先を記録。共通制御が処理中のまま記録を照会可能にし、`DraftStore.releaseSaved` で保存対象だけを解放する。入力を含む読取り状態を公開し、終了時刻を反映してロックを解放する。正常応答は保存済み回戦へ303。直近同一再送も同じ場所へ案内する。
6. 完了記録は既存の最小情報だけを持ち、Summary・担当者・札・確認・基準を保持しない。次回戦を自動作成しない。結果GETは正式ReadinessGuardの読取り範囲でGameServiceの保存済み回戦検算を使う。照会GETは既存の所有者別スナップショットだけを読み、DB・入力・操作記録・期限・発行数を変えない。

## 3. 変更ファイル

- `src/main/java/jp/hanaawase/` の `web/application/RoundCommitService.java` と `web/controller/RoundCommitController.java` を追加。`persistence/GameService.java` から対象確認と接続引数付き回戦読取りを共有。RoundDraftServiceに照会IDの照合を追加。
- SecurityConfigのPOST許可、CardInputControllerのフォーム解析共有、OperationStatusControllerの確認先、`src/main/resources/templates/` のoperation-status.html・error.htmlと新規saved-round.html。
- `src/test/java/jp/hanaawase/web/application/` のRoundCommitServiceTest・RoundCommitFailureTest・RoundCommitMvcTestを新設。`scripts/ubuntu-suites.txt` に前2クラスを追加。正式READYを用いるMVC試験は既存のWindows全件側で実行する。
- `src/test/distribution/jp/hanaawase/web/lifecycle/` のDistributionBrowserIT・DistributionResourcesIT、本報告と[最新状態](phase2-current-status.md)。削除なし。依存関係、DBスキーマ、札マスタ、採用ルール、得点計算、OSロック設計は変更していない。

## 4. 受け入れ条件・異常時の観測

| ケース | 観測 |
|---|---|
| P2-C18、49、53、67 | 12回分のQをfixtureで1回ずつNEW作成・保存。毎回解放後にNEW・EDIT・未受付は0件。次のNEWがあっても直近同一再送は入力・世代・時刻を変えない。次の保存後は旧記録が照会不能になり旧POSTも拒否。1・3確定時に2を保存し、結果は2を指す |
| P2-C12、15～16、53、65、73～76の保存前条件 | 旧C・段階違い・未確認担当者・空を含む保留・旧タブ・EDITと起点NEW・別所有・期限到達・旧起動の要求を拒否。CSRF欠落／不正403、必須フィールド欠落・重複や範囲外400、未知トークン・照会ID差替え・別対象・追加入力409。UPDATE_INPUTとSAVE_EDITは流用不可 |
| P2-C19-02、65～66 | 受付条件を通らない要求は未消費。未受付の明示取消後の遅着は拒否。受付後の接続開始前失敗はREJECTED_BEFORE_EXECUTION、入力保持、旧トークン再実行不可。受付後の明示取消も拒否 |
| P2-C19-01、68 | 2人目の結果、札27、表菅原の挿入後に個別にABORT。ROLLED_BACK、専用DBの全バイト一致、接続残数0。担当・A/B・補集合Cの元データ・旧基準を維持し、進んだ改訂に確認を対応付けた。新フォーム・新トークンの明示POSTだけ成功 |
| 設計9.2、E08 | 発行後の固定名変更は書込みTX内で競合。rollback確認後に409、DB非更新。旧基準の再発行も拒否。基準を自動更新しない |
| P2-C18～19、64～66、68 | 接続終了後の記録直前とdraft解放後の公開前で停止し、31分経過させた。前者はIN_PROGRESS、後者はCOMMITTEDで共通更新ロック保持。再送・終了・取消・フォーム準備・別所有取得はBUSY。解除後に元の1回だけ保存し、処理終了時刻を反映 |
| P2-C19-03、68～69 | SQLite側の自動rollbackで呼出側がROLLBACKを確認できない場合は行がなくてもUNKNOWN。COMMIT後の記録確定失敗はDBに1回戦あり、共通契約のUNKNOWN。解放後の公開失敗はCOMMITTEDを維持。いずれもrecoveryRequired、2時間後も更新・取消・所有移譲不可。操作を補完・再実行しない |
| P2-C32、68～69 | MockMvcで応答返却時にIOExceptionを注入。正常反映済みのまま手動照会・GETを繰り返し、Qの140／−135／−5を取得。取得失敗と保存状態は独立。UNKNOWNでも現在の保存内容を参照でき、行の有無で成否を確定しない |

## 5. 検証と証拠

Windows、JDK 21.0.13.1、オフラインMaven 3.9.11。以下は `build/phase2-verification/runs/` 配下。各回の時刻はenvironment.log、コマンドはcommands.log、入力はsource.sha256、判定はstatus.txt。Focusの件数はAllに合算しない。

- 着手前Checkで前工程の `20261213-115359-569-All` PASS・入力一致を確認。Gitはmain f496cdeで差分なし。専用Java・Chromium、共通検証ロック、JUnit領域のDB・ロック残存なし。
- `20261213-145815-530-Focus` は試験側の非static内側型の参照でコンパイル失敗。UpdateCoordinator.AcceptedUpdateと修飾した。`20261213-145857-536-Focus` は26件合格後、並行して追加したMVC試験等の入力変更検知でFAIL。どちらも最終合格の根拠には含めない。
- `20261213-150106-542-Focus` は入力固定で新規3クラス30件合格。
- `20261213-150444-665-Focus` は第7節の修正後、RoundCommitMvcTestと既存DatabaseUpdateMvcTestの8件合格。
- `20261213-150655-049-All` は通常1,067件合格、配布9件中3件不合格で停止。STEP07のC確認フォームと担当者確認フォームをcommitへ送ると、未実装時の503を期待した2件に対し実際は409。新しいsaved-round.htmlも配布資源の厳密な一覧に未登録だった。
- 08-Bの受付契約に合わせて上記2件を409に固定し、CSRFなし403・担当確認待ちの状態不変を追加。通常S05のボタン無効、保存フォームなし、DB非更新の検査を維持。JARの完全一致リストに新規1ファイルを追加。別の専用NEWを用い、Playwrightの同一ブラウザセッションでPOSTと同一再送が各303、DB1件・draft解放、手動照会からの結果表示を確認する試験を追加した。
- `build/phase2-verification/step08-b/20261213-160502-browser/` は上記の追加試験と配布物検査の個別確認。既存JARと再コンパイルした試験で2件合格（command.log、input.log、browser.log）。初回Allから検証入力の変更は配布試験2ファイルだけ。入力変更があるため共通Distributionの再試行条件に該当せず、Allを再実行。
- 最終 `20261213-160604-619-All` は16:06:04～17:05:36、終了コード0、PASS。終了後のCheckは `same inputs=True`。専用Java・Chromium・Nodeと共通検証ロックの残存なし。今回作成のMVC・HTTP試験領域に残るDB・lockファイルは読取り用の排他オープンと解放を確認した。

| 区分 | 結果 | 最終All内の証拠 |
|---|---|---|
| Maven通常・CIレポート検査 | 42スイート1,067件合格。新規はサービス16・異常時10・MVC4。失敗・エラー・スキップ0 | `surefire-summary.log`、`surefire-reports/TEST-jp.hanaawase.web.application.RoundCommit*.xml` |
| 配布・CIレポート検査 | 4スイート10件合格。失敗・エラー・スキップ0。Playwright 1.58.0／Chromium 145.0.7632.6の3件を含む | `failsafe-summary.log`、`failsafe-reports/`、`distribution-reports/` |
| Phase1単独 | 62＋7,778＋164＝8,004件合格 | `phase1.log` |
| Node 22.22.0 | データ・スキーマ検証とも終了コード0 | `node.log` |

配布JARの通常画面経路では試合7件・回戦と全明細0件、外部要求0（browser-round-counts.txt、browser-network.txt）。別の専用Spring環境では確認済みNEWをfixtureで用意し、Chromiumとセッションを共有するPlaywrightリクエストで本番POSTを送った。手動照会からブラウザで結果を開き、甲140点・乙−135点・丙−5点を確認した（saved-round-fixture.png）。通常S05のボタン経由の検証とは区別する。

## 6. 実利用データ保全

サービス試験の専用DBとhomeは `build/tmp/junit/` 以下、MVCは同領域の `round-mvc-*`、保存のブラウザ試験は既存fixtureの `build/phase2-verification/step05-4-D/http/run-*/`。DB障害注入・記録失敗・確認用データ変更は試験側だけで行った。共通の `build/tmp/verification/`・`build/tmp/phase1/`・`build/phase2-verification/maven-home/`・既存配布試験領域を使用。ビルド出力は `target/` と `build/` 配下。実利用DB・実利用home・バックアップや開発起動は使用せず、OS設定の恒久変更、ロックの強制削除なし。

## 7. 問題と未実施範囲

- 結果GETでGameService生成時のマスタ読取り例外も404に分類し得る点をレビューで検出。既存の接続引数付き回戦検算へ直接委譲し、対象なし404と読取り・検算失敗503を区別した。専用DBで画像パス不整合を注入した時の503と復元後の再表示、得点不一致の503を確認した。いずれも保存結果を上書きしない。
- UNKNOWN時は結果IDがない。操作記録に残るROUND対象から現在の回戦への読取りリンクを作り、行の有無から成否を判断できない旨を表示する。GETが404でもUNKNOWNを維持した。
- 通常S05からの保存、正式S06の全明細と表示障害のブラウザ試験は08-C。今回の応答中断はテスト用Filterによる注入。実機の通信断・電源断・native資源障害、Ubuntu・リモートActionsは未実施。12回戦と欠番は専用fixtureを使い、STEP09の開始・再開画面からの試験は含めていない。

## 8. 08-Cへの受渡し

1. S05のNEWを表示する際は、表示するBoardのdraft.id・data.target()・operation.bootId／generation・draft.revisionから `FormStore.Form`（Kind.DRAFT）を組み立てる。正式 `ReadinessGuard.withUpdateDatabase` の範囲で `RoundCommitService.issue(caller, db, form)` を呼ぶ。表示後に古い札と新改訂を組み合わせない。発行前に読取りTXで対象・旧基準を照合し、発行は共通ロックで同じ版を再確認する。変更がなければ同一Issuedを返す。停止・競合時に汎用issueで代替しない。
2. `POST /drafts/{id}/commit` は application/x-www-form-urlencoded。本文に `bootId`、`generation`、`revision`、`gameId`、`roundNo`、`operationToken`（Issued.value）、`inquiryId`（Issued.inquiryId）を各1つ、Spring SecurityのCSRFを別に付ける。URLクエリ不可。NEW保存に固定し、札・担当者・得点・モード・戻り先を送らない。D04・C確認のトークンは使えない。
3. 応答中断に備え、照会IDだけを使う `GET /operations/{id}/status` と `/recovery` の手動導線を持たせる。自動再送・自動照会は行わない。未受付の明示失効には既存のCSRF付き `POST /operations/{id}/cancel-unaccepted` を使う。rollback後は最新フォームの発行からやり直す。更新停止中は再送・取消をせず、旧プロセスと接続・ロックの終了後に同じDBで再起動し、保存内容を確認する。
4. 正常時は `GET /games/{gameId}/rounds/{roundNo}` が303の行き先。今回の最小表示を08-Cで拡張する。保存済みRoundViewを読み、欠番時も指定番号で確認する。保存POST・入力の復元・次回戦の自動開始は不要。正式EDIT、修正・削除と起点NEWのnextBaseSnapshot、再開・次回戦・履歴・成績・代打はSTEP09。

## 9. 完了判定

**STEP08-B完了。** 条件1～7は第2・4節の保存受付、再送、異常時と照会の検証、条件8は最終All、条件9は第8節で確認した。担当範囲に重大な未解決事項はない。08-C・STEP09は未着手。
