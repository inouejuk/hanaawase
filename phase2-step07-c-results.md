# Phase2 STEP07-C 成果報告

2026-12-13（JST）／`main 4e52da8ab593a7dd8bce9bf71deaa0cc45dd1c25` ＋今回の差分。開始時の作業ツリーは変更なし。開始時Checkでは前回All（`20261213-071420-431-All`）のPASSと入力一致を確認した。

## 1. 目的と範囲

[07-A](phase2-step07-a-results.md)・[07-B](phase2-step07-b-results.md)の取り札処理をSTEP05の共通制御とSTEP06の試合開始に結合した。[要件](phase2-requirements.md)、[画面設計](phase2-screen-design.md)のS02～S05・6.3・7章、[システム設計](phase2-design.md)の5.2・6・9・10・14.4～14.5、[テストケース](phase2-test-cases.md)の対象部分に従った。新しい試合の第1回戦はS01で担当確認済み。次回戦・再開の確認待ちNEWとEDITの作成に限ってテスト用の起点を使った。計算・保存、正式な再開・編集開始は実装していない。

## 2. 接続と修正

- 担当確認待ちのNEWに限り `GET /drafts/{id}/participants` で試合・回戦・予定数・固定親・枠ごとの固定名と登録番号を表示する。基本候補は作成側のdraftから受け取る。第1回戦に前方の確定がない場合は単独所属だけを初期選択し、複数所属の枠は明示選択を必須とした。同枠の無効化済み既存所属者も区別して扱う。
- 候補のままでも同じURLへの3IDのPOSTが必要。所有・改訂・対象を確認し、固定ValidatedDatabaseの単一接続・読取TXで最新の最小欠番、予定数、人物存在、同試合・対応枠の所属を取得・照合する。3人の重複と不正IDを拒否し、入力エラーでは選択可能な値を再表示する。接続終了後に成功時だけ確認済みにする。以降のNEW／EDITは共通の所属照合を通し、EDITの担当者変更にはこのPOSTを使わせない。
- S01で復帰リンクの回戦番号と終了POSTの対象が第1回戦に固定され、第2回戦以降で誤表示・正当な終了の拒否が起きる構造だった。draftの番号と確認状態で復帰先を決め、終了時は送信した試合・回戦をサーバー側の対象と照合する。EDIT中は修正へ戻し、起点NEWの直接操作も拒否する。
- EDITのS02～S05は4ボタンと通常終了経路を隠す。破棄確認を必須にした `POST /drafts/{id}/cancel-edit` を既存のCANCEL_EDITに接続した。共通受付と戻り先検証の成功時だけEDITを解放し、サーバー保持のreturnContextで303を返す。起点NEWの確認・保留・基準と保存済みDBは不変。D04の取消は従来どおり更新を送らない。
- すべての追加POSTでSpring SecurityのCSRF前段検証、正式ReadinessGuard、RoundDraftService、UpdateCoordinatorを使用。担当確認・編集取消・通常選択は設計9.1のメモリ更新で、DB更新用トークンを発行しない。D04承認・C確認は既存のUPDATE_INPUTトークンを再照合する。自動延長通信・永続化なし。試合開始以外の今回の本番入力では書込TX、COMMIT観測、結果記録、nextBaseSnapshot取得、成績集計は発生しない。

## 3. 変更ファイル

- `src/main/java/jp/hanaawase/web/` の `application/{CardInputService,CardSelection}.java`、`controller/{CardInputController,GameSetupController}.java`、`config/SecurityConfig.java`。
- `src/main/resources/templates/` の `participants.html`（新規）、`setup.html`、`first-round.html`。
- `src/test/java/jp/hanaawase/web/application/` に `CardInputControlTest`、`RoundParticipantsTest`、`CardCandidateExchangeTest` を追加し、`CardSelectionTest` を拡張。`src/test/distribution/` の `DistributionBrowserIT` と `DistributionResourcesIT`、`scripts/ubuntu-suites.txt` を更新。
- 本書、[STEP07全体](phase2-step07-results.md)、[最新状態](phase2-current-status.md)。管理対象ファイルの削除、依存・テーブル・札マスタ・Phase1計算の変更なし。

## 4. 統合検証

| 対応 | 今回の検査と観測 |
|---|---|
| P2-T09～16・24・40 | 配布JARでS01→S02→S03→S04→S05。0/2/4枚、奇数月の保持、48IDと画像、重複・欠落・画像失敗、補集合、直接POST、戻り・再確認。Q・SPLIT・ALL-A/B/Cを別試合で確認した。 |
| P2-T25～30・50～54・62 | 第2回戦の親Bと4ボタンを3幅で確認。欠番2・4、確定0、複数所属、無効化済み出場0、同名別IDと異なる現在名、別試合・別枠・旧番号・改訂・別所有を検査した。保留B月1枚からS01・準備中の個人成績案内を経て復帰。保留A月3枚のまま新試合・終了の破棄を取り消し、EDIT訂正・取消後も起点が一致。 |
| P2-T30・51～53・63～69・76 | NEW1＋EDIT1、EDIT単独、入れ子拒否、同一所有でも起点凍結。29分59.999秒、30分、30分超を固定Clockで比較。読取り・フォーム準備・未送信選択で延長なし。通常失効で両枠と旧トークンを整理した。独立したApplicationLifecycleと共通制御を同じ専用home・DBで再起動して旧要求を拒否した。 |
| P2-T30・52・63～69 | 保存済みQを読むだけの試験用TXをラッチで止め、31分経過中の入力・取消・終了・別所有取得を拒否。rollback確定なら入力・確認を保持して取消可能。rollback成否不明、COMMIT後の反映失敗は記録を区別し、両方で更新停止を維持。正式な修正保存は未実施。 |
| P2-T70～72 | Phase1のRoundCalculatorで11候補群の全置換26通り×3枠分割×2モード＝156件。藤島・桐島の全4枚同枠をさらに48件。各人の札ID・札点・全16役の成立／加算／除外・役点・回戦得点を固定期待値と比較。月別偶数と島役不成立の分割も確認した。不正ID等の拒否は別の2件で24変種。現行画像の該当0組を維持した。 |
| P2-T73～76 | M0／M1／M2／M3／MALL／MREMOVE／MODD3、D04取消・承認、旧承認の差し替え・遅着拒否、重複のみ解除、B訂正と再確認、共通ロック公開前の一体性を再検証した。 |

## 5. 最終検証・証拠

Windows 11（Maven報告）、PowerShell 5.1、Microsoft JDK 21.0.13.1、Maven 3.9.11オフライン、Node 22.22.0。以下は `build/phase2-verification/` からの相対パス。先行試行を最終件数に加算していない。

| 時刻 | 対象・結果 | 証拠 |
|---|---|---|
| 10:01～10:03 | Focus 233件中209件成功、24件失敗。第7節参照 | `runs/20261213-100109-515-Focus/` |
| 10:03～10:10 | 訂正と担当者試験追加後の重点Java 228件、配布ブラウザ・資源3件成功。非cleanのため当該コマンドのログだけを集計 | `step07-c/20261213-100339/maven.log`、source.sha256 |
| 10:10～11:06 | 最終ソースで `powershell.exe -NoProfile -File .\scripts\verify.ps1 All` PASS。通常36スイート896件、配布4スイート9件、計905件成功。失敗・エラー・スキップ各0。Phase1単独62＋7,778＋164＝8,004件成功。Nodeのデータ・スキーマ2本成功（スキーマ12項目） | `runs/20261213-101032-514-All/` のstatus.txt、environment.log、commands.log、source.sha256、各summary・reports、phase1.log、node.log |
| 11:07～11:09 | Chrome 158.0.8127.109・Edge 159.0.4402.55の専用プロファイルで担当確認とEDIT取消を確認。768×800、1024×768、1280×800、1920×1080、1920で200%。255文字の固定名、同名別ID、無効所属、キーボード操作、横幅、主要操作44px、取消後の起点とDB一致 | `step07-c/VerifyParticipants.java`、`step07-c/display-20261213-110809/` のversions.log、display.log、source.sha256、画面20枚 |

新規3クラスは合計219件（同等札206、共通制御10、担当3）、既存CardSelectionTestに1件追加し、07-Bの676件から220件増加した。Java Playwright 1.58.0／Chromium 145.0.7632.6の2件は配布9件に含む。最終Allの `distribution-reports/` にparticipants.png、s02-round2-*.png、d04-m1.png、s04-q-*.png、s05-q-*.png、browser-round-counts.txt、browser-network.txt（外部要求0件）。JARは `target/hanaawase-1.0.0.jar`、SHA-256は `b57add09b753971ec801339679e7c45e0e5533a80d3b68a1d501adfa62a903bd`。

[CI](.github/workflows/ci.yml)のWindows全件探索と `scripts/verify-ci-reports.ps1` の通常・配布検査で欠落なし。OS非依存の同等札試験はUbuntu明示リストにも追加。正式READYを使う担当・共通制御とブラウザの業務操作はWindowsで実行する。ローカルの検査とリモート実行は区別した。

## 6. 実利用データ保全

標準の `build/tmp/`、`build/phase2-verification/`、Phase1の既存専用領域を使用した。試験用DBはSTEP06で試合が作成された直後、または保存済みQ等を準備した直後を基準に、入力・確認・訂正・取消後と全バイトを比較。配布ブラウザ終了後の専用DBはgamesが7件、rounds・round_results・captured_cards・round_yaku_resultsが各0件。実利用DB・利用管理記録・バックアップは試験対象にせず、開発起動・データ操作・実ファイルの追加照合も行っていない。Git上のdb配下に変更なし。終了後CheckはPASS・入力一致。CIMのプロセス照会が拒否されたため、Get-Processで開始時刻を絞って残存なしを確認した。共通検証ロックは解放済みで、表示試験の専用DB・ロックファイルは排他的に読取り可能。証拠は `step07-c/final-check.log`。

## 7. 修正根拠と残る制約

- 最初の重点試験で新しい固定期待値の6月・10月分割24件が不一致。第三枠に残る44枚には蝶または鹿と青短札がない。[Phase1要件6章](phase1-requirements.md)とCSVから全取り470点のうち青短40点・猪鹿蝶20点が外れ、役点410、3人の得点は分割順に−487、−492、979となる。期待役集合は当初から両役を除外しており、点数欄だけに20点分の誤りがあった。新規試験の固定値を訂正して同じ全置換を再実行。既存試験の条件・期待値は維持した。
- 追加表示検査の初回（`step07-c/display-20261213-110703/`）は取消後の復帰URLが一致するとすぐにブラウザを閉じ、配信中の応答でgetOutputStream関連の例外がログに残った。検査側で画面を離れる前と閉じる前に48画像の読込完了・自然幅と進行ボタンの有効化を待った。再試験では両ブラウザで応答エラー0件、DB一致。配信途中の切断時にログが残り得る点はSTEP10の通信中断試験でも区別する。
- 実物札によるP2-C72-01とC72-02の実物比較は未実施。画像、候補群の計算不変性から実物の同等性は判断していない。別PC、モバイル、実戦、独立手計算、性能20回・p95、対象OSの全配布条件はSTEP10。UbuntuとリモートActionsは今回は実行していない。
- S10起点の取消は指定された履歴URLへの303までを確認。履歴本体とそこへの画面復帰、S09／S11／S12／S13の正式な入口・結合はSTEP09で検証する。通常S02の4ボタンは準備中と明記して無効。正式な次回戦・再開時は作成側が同一読取TXで最小未登録番号t、t未満の最大確定番号の担当候補、所属・基準を準備する。入力画面では候補や基準を取得し直して自動更新しない。

## 8. STEP08への受渡し

| 情報 | 正本と使用条件 |
|---|---|
| 対象・版 | 現所有者の `RoundDraftService.View` のoperationからbootId・generation、対象の `DraftView` からid・revision・mode。dataは `DraftSeed` のgameId・roundNo・totalRounds・baseSnapshot・returnContext。EDITには別途originがある。 |
| 担当者 | `Input.playersBySeat` の順がA/B/C（seat_no 1/2/3）。同一試合・同じ枠の `Membership` からplayerId、nameAtGameを照合する。固定名の表示はBoard.seats。枠番号と人物IDを混同しない。 |
| 確認と札 | participantsConfirmed、C_CONFIRMED、confirmedRevision＝現revision、pendingACardIds／pendingBCardIdsが両方nullを要求。空リストの保留も不可。`CardSelection.confirmedRound(master, draft)` がA・Bを再検証し、全48IDの補集合Cと各月0/2/4を確認して枠順の3件のPlayerCardsを持つ既存 `ScoreModels.RoundInput` に変換する。S05もこの変換を使う。Cの申告や別の確認データは保持しない。 |
| 保存受付 | 変換だけでは古いDraftViewと最新状態を区別できない。STEP08では現在のサーバー側draftを共通ロック下で特定し、フォーム・所有・期限・対象・版・段階・状態を照合する。S05の表示値や入力用トークンは使わず、現在のDRAFTフォームに対する専用SAVE_NEW（修正はSTEP09のSAVE_EDIT）を発行し、CSRFと別に照合する。 |

`RoundDraftService.updateDatabase` で要求の同一性・直近再送を扱う。受付前の対象revisionと確認の対応を検証し、共通受付で進む改訂と混同しない。BEGIN IMMEDIATEの同一接続・同一TXで試合全体のbaseSnapshot、番号・所属・マスタ・配分を再検証し、Phase1計算と一括保存を行う。既存の自己接続版saveRoundを外から包まず、Connectionを受ける処理の抽出は保存工程で行う。COMMIT観測→接続終了→操作結果記録→保存対象解放・必要な反映→公開→ロック解放を維持する。rollbackは入力保持、UNKNOWN・反映失敗は全更新停止。修正時の起点比較と同一TX内のnextBaseSnapshotはSTEP09。

## 9. 完了判定

**STEP07-C完了。** 共通入力・取消・保留と更新停止を確認し、S05の受渡し条件を固定した。STEP07を阻害する既知の重大な未解決事項はない。STEP08の実装には着手していない。
