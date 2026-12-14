# Phase2 STEP09-B　次回戦・試合一覧・試合再開

## 1. 目的・範囲

S06からS07の「次回戦へ」を使って予定回戦を進め、再起動後もS09から保存済み試合を再開できるようにする。対象は[設計14.4](phase2-design.md)の09-B。S02の履歴・再開を接続し、代打・修正・削除・個人成績詳細は後続工程に残す。

## 2. 実装概要

- S09は開始日時降順、同日時は試合番号降順。確定数、予定数、固定名、次の入力番号・親枠を示す。終了済みは履歴と最終結果へ案内。S02から履歴や一覧へ進むときは未送信のA札も既存の保留処理で保持する。
- 一覧・結果のGETではNEWを作成・置換しない。操作可能な所有者だけに対象・操作別の確認フォームを用意する。同一対象は「入力へ戻る」で既存NEWを案内。別対象はD04の承認、旧ID・revisionを要求する。
- POST `/games/{g}/drafts` と `/games/{g}/resume` はHTTPのCSRF検証、正式ReadinessGuard、操作所有・期限、UpdateCoordinatorと共通フォームの世代・改訂・対象検証を通す。EDIT中、処理中、更新停止時は切替不可。読取りTXと接続終了後にだけ共通枠へ公開し、先行破棄しない。終了済みならS08へ戻し、既存入力を置換しない。
- `GameResumeService.prepare` が同一Connection・読取りTXで全確定回戦を照合し、`Game.nextRoundNo()`、枠別所属、対象より前で最大の確定回戦の実担当者、`GameSnapshot.fingerprint` を取得。前方確定なしは各枠1人だけ初期選択し、複数なら選択を求める。札は引き継がない。
- 直前番号のNEW保存成功を同じ所有者の直近記録で確認でき、欠番のない連続進行ならS02へ。再開・非連続時等は既存の3人確認へ進み、確認POST成功まで札入力を許可しない。無効化済みの同枠既存所属者も選択可能。確認した次の親の固定名は同じ試合・番号のNEWを持つ所有者にだけ表示する。
- 一覧・入力準備・担当者確認ではDBを更新しないため、DB更新用操作トークン、書込みTX、nextBaseSnapshotやCOMMIT後の操作記録確定は対象外。回戦保存は[STEP08総括第8節](phase2-step08-results.md)の既存経路を使用。Phase1計算、同一更新TXでの基準照合、COMMIT観測・接続終了・結果記録後のNEW解放、rollback時の保持、UNKNOWN・反映失敗時の更新停止を維持する。

## 3. 変更ファイル

- 新規 `GameResumeService.java`、`game-list.html`。既存のGameService、RoundDraftService、CardInputService、SecurityConfig、GameResultsController、RoundCommitController、GameSetupController、CardInputControllerを変更。
- 画面は `game-results.html`、`fragments/common.html`、`first-round.html`、`setup.html`、`error.html`、`operation-status.html` 等。案内はREADME.txtとphase1-guide.md。
- 新規 `GameResumeMvcTest.java`、`GameResumeTest.java`。GameResultsMvcTest、CardInputControlTest、CardInputServiceTest、DistributionBrowserIT、DistributionResourcesIT、Ubuntu対象一覧、CIレポート検査を更新。本報告と[最新状態](phase2-current-status.md)を更新。09-Aの未コミット差分を保持。削除ファイルなし。

## 4. 受け入れ条件・ケース対応

| [テストケース](phase2-test-cases.md) | 09-Bでの確認内容 |
|---|---|
| P2-C21、C25 | GameResumeMvcTestで3・6・9・12回戦の明示開始と保存、各回の枠解放、二重要求の拒否、親と4ボタン。2を埋めて5に進むときは4の実担当者を候補にし、確認前の札画面を拒否。GameResumeTestで読取り中に別接続から所属追加、旧基準での保存拒否 |
| C26～27 | 一覧・履歴・詳細と入力復帰、確定0件・複数所属・欠番、3人確認、終了時の結果参照。GameResultsMvcTestで所有者と他セッションの表示、保留札とDB不変 |
| C30・C50、T31～32・T48～54関連 | 未承認、旧世代・改訂、他セッション、期限切れ、CSRFなし、処理中、切替先の変化・破損時に置換しない。D04取消・成功を配布ブラウザで確認 |
| C62の再開部分 | 現行版で無効化済み・出場0件の同枠所属者を選択でき、確認で所属・有効状態を更新しない。S12と過去修正、削除操作との結合は09-C～E |
| T38～39の実装済み範囲 | 配布JARで12回戦の連続進行、次の試合を入力中に終了・再起動し、保存済み回戦だけから再開する。OS再起動を含む最終版はSTEP10 |

## 5. 検証と証拠保存先

2026-12-14（JST）、Windows、`main d3f166c` ＋09-A・09-B作業差分。以下の証拠は `build/phase2-verification/` 配下。各回の件数は合算しない。

- 前セッションの `runs/20261214-074434-831-Focus/` は49件、`step09-b/20261214-080535/browser.log` は配布2件合格。続く `runs/20261214-081121-105-All/` は08:45の通常試験中に記録が途切れ、RUNNINGのまま残った。再開時のCheckは入力一致、実行プロセス・共通検証ロックなし。中断理由は未確定。
- 今回の `runs/20261214-095636-877-All/` は修正前に開始し、第7節の問題に対応するため今回のSurefireプロセスを特定して中止。終了コード1、FAIL。上記2回は全回帰の合格に含めない。
- `step09-b/20261214-095930-mvc.log` は対象3件中2件失敗。修正後の `step09-b/20261214-100132-mvc.log` は同じ3件が全件合格。
- `runs/20261214-100313-202-All/` は通常1,216件合格。配布12件中10件合格、ブラウザの2件でエラーのためFAIL。原因と変更は第7節。Phase1単独・Nodeには未到達。
- `step09-b/display-20261214-114356/` の VerifyResume.java、versions.log、results.log、画像66枚。Chrome 158.0.8127.109とEdge 159.0.4402.55の専用プロファイル・ヘッドレスでS09、再開後のS02、D04を768×800、1024×768、1280×800、1920×1080、1920幅の200%（CSS幅960）で確認。計30通りで横はみ出しなし、主要操作44×44以上。255文字の固定名、Enterでの再開、担当者確認後の親、履歴参照・切替取消での保留A保持、切替後の旧入力拒否と新入力0枚、前後のDBバイト一致も確認した。
- `runs/20261214-114601-255-All/` は直前のAllと `source.sha256` を比較し、変更は配布テストのDistributionBrowserIT.javaだけと確認した。12:51に利用者の指示でDatabaseUsageRegistryTest実行中に中断。通常896件終了、失敗・エラー・スキップ各0件。今回のSurefire子JVMを識別して停止し、終了コード1、FAIL。残りの通常・配布・CIレポート検査・Phase1単独・Nodeは未実施。

## 6. 実利用データ保全

専用DB・home・tmpと既存オフラインキャッシュを使用。実利用DB・home・バックアップ、既存8テーブル、札マスタ、得点計算、配布版のロック設計を変更していない。環境の恒久変更、ロックファイルの強制削除、commit・push・resetなし。

中断後の `step09-b/pause-1251.log` で共通検証ロックなし、プロジェクトのJava・javac・Chromium headless shell残存0件を確認。今回の専用領域のDB・ロック等619ファイルを読取り専用で排他的に開き、使用中0件。

## 7. 問題・未解決・未実施

1. **切替先の不整合で元入力を失う問題**　旧実装は候補に使う直前回戦だけを照合していた。試合1の3人確認済み入力から試合2の第3回戦へ切り替える際、第2回戦が正常で第1回戦の得点だけが札と不一致だと、D04後に303で切り替わり、後の保存時には全回戦検算に失敗する。切替前に `GameService.history(c,id)` で全確定回戦を検算し、その結果から候補を取り出すよう変更。専用DBで503、旧入力・確認・基準を含む操作状態とDBバイトの不変を検証した。
2. **担当者確認後も親が未確認と表示される問題**　共通表示が「担当者未確認」に固定されていた。第5回戦の担当者を確認しても親Bに丁が表示されない事象を再現。確認済みNEWと親枠の所属から固定名を解決するよう変更。09-Aの一律未確認の期待を画面設計5.6に合わせ、所有者は固定名、他セッション・確認前は未確認と個別に検査する。
3. **保存状況からの遷移試験でリンクが重複**　手動照会と応答切断後の2件で、既存の「保存済みの回戦を確認する」を部分一致で探すと新設の「試合一覧から履歴と保存済みの回戦を確認する」も該当し、Playwrightがクリックを拒否した。詳細は10:03開始のAllの `failsafe-reports/*DistributionBrowserIT.txt`。両試験を完全一致指定に変更し、遷移先・得点・保存件数等の検査を維持した。入力変更があるためDistribution単独の再試行を使わずAllで再検査する。

## 8. 次工程への申し送り

09-CはS02の代打・復帰。再開時の無効化済み同枠所属者の例外をS12へ広げない。同一担当者なら入力・有効確認を維持。所属の追加と出場記録を区別し、継続時は同じ書込みTXで取得した基準を成功後にだけ反映する。09-D修正、09-E削除と欠番、09-F個人成績・統合は未着手。

## 9. 完了判定

2026-12-14 12:51（JST）時点では利用者の指示で中断し、完了判定を保留した。再開後の最終判定を以下に記す。

### 再開後の最終検証と判定

2026-12-14 23:04～12-15 00:27（JST）、Windows、`main d3f166c` と09-A・09-Bの作業差分。開始前のCheckと `source.sha256` の照合で中断時と同じ入力を確認し、`powershell.exe -NoProfile -File .\scripts\verify.ps1 All` を最初から実施した。終了コード0、PASS。証拠は `build/phase2-verification/runs/20261214-230429-991-All/` に保存した。今回の再開でソース・試験は変更していない。

| 対象 | 今回の結果 | 証拠 |
|---|---|---|
| Maven通常・ローカルCIレポート検査 | 47スイート1,216件合格。試合再開のMVC 14件と同一読取り・保存時競合1件を含む | `surefire-summary.log`、`surefire-reports/` |
| 配布・ローカルCIレポート検査 | 4スイート12件合格。Playwright 1.58.0／Chromium 145.0.7632.6の5件を含む。通常・配布とも失敗・エラー・スキップ各0 | `failsafe-summary.log`、`failsafe-reports/`、`distribution-reports/` |
| Phase1単独 | 62＋7,778＋164＝8,004件合格 | `phase1.log` |
| Node 22.22.0 | データ・スキーマの両検証が終了コード0、スキーマ12件合格 | `node.log` |

第7節3の手動照会と応答切断後の遷移は、リンク名を完全一致にした `confirmedNewFixtureSavesOnceAndOpensTheResultFromManualInquiry` と `packagedRoundCommitAndRestart` がともに合格した。`distribution-reports/full-game.txt` で12回戦の連続保存、別試合の第2回戦入力中に終了後、再起動してD04取消・切替・3人確認を経た再開を確認した。3試合の保存回戦数は12・3・0、外部要求0件。第5節のChrome・Edge確認は前回の実績。

終了後のCheckは `Latest All PASS, same inputs=True`。`target/hanaawase-1.0.0.jar` は配布記録と一致。実利用DBのSHA-256とGitのステージ内容は開始前後で一致し、実利用home・バックアップへの書込みなし。00:27の確認で共通ロックなし、今回起動したJava・javac・Chromium・Nodeの残存0件。専用領域のDB・ロック等1,628件を読取り専用で排他的に開き、使用中0件。異常系・中断・復旧試験の付随ファイル11件は保持した。証拠は `resume-baseline.log`、`final-check.log`、`release-check.log`、`release-directories.txt`、`sidecars.log`。

**STEP09-B完了。** 第7節の3件は解決し、担当範囲に重大な未解決事項なし。09-C以降は未着手。Ubuntu・リモートActions、実機でのOS再起動を含む最終版の検証はSTEP10で行う。
