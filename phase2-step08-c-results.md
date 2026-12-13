# Phase2 STEP08-C　S05からの保存・S06回戦結果と統合検証

## 1. 目的・範囲

2026-12-13（JST）。`main 3cce583` ＋本差分。開始時の作業ツリーはクリーン。関連Javaプロセス・検証ロック・検証DBの残存ジャーナルなし。Checkは直近の `20261213-160604-619-All` がPASS・入力一致のため、着手前の全回帰は省略した。

[07-Cの確認契約](phase2-step07-c-results.md#8-step08への受渡し)、[08-A](phase2-step08-a-results.md)の計算・保存、[08-B](phase2-step08-b-results.md)の正式受付・結果管理を通常画面に接続した。試合開始から第1回戦を保存して参照するところまでが今回のWeb操作範囲。

## 2. 実装概要

- **S05**　サーバーのBoardと同じNEWのID・対象・bootId・世代・revisionを使い、正式READY下で `RoundCommitService.issue` を呼ぶ。専用SAVE_NEWトークンと照会IDを発行できたフォームだけを描画。JS有効時は全48画像の読込みを待ち、送信中は連打を止めて状態を通知する。画像失敗時は再取得できる。サーバー側の再検証・排他は常に有効。EDITは「修正保存は未実装」と表示し、送信フォームを作らない。
- **保存と照会**　CSRF付き `POST /drafts/{id}/commit` が正常反映まで終了したら303でS06へ移動する。画面の札、C申告、得点、戻り先は受け取らない。S05から照会・復旧を別タブで開ける。S01には所有者に限り、処理中または直近の受付記録がSAVE_NEWなら照会リンクを表示。操作記録・処理状態・再試行先は一度に公開された同じ状態から読む。
- **S06**　`GET /games/{gameId}/rounds/{roundNo}` で `ReadinessGuard.withDatabase` を通し、単一の読取りTXで `GameService.game(c,id)` と `GameService.round(c,game,no)` を実行する。SQLiteの保存内容をPhase1で検算した `RoundView` が表示の根拠。draft・所有・POST・独立キャッシュは不要。GETで入力作成、期限延長、DB更新を行わない。
- **表示**　試合番号、対象／予定回戦、保存状態、A/B/Cの実担当者の固定名・登録番号、枚数、札点、全成立役と所定点・加算区分、役点、符号付き得点と合計、札IDの展開を提供。現在の親は `RoundView.dealer()`、次回戦は `Game.nextDealer()` を使う。欠番時も最小未登録番号の固定枠と「担当者未確認」を表示し、完了時は「次回戦なし」。累計ボタンは準備中として無効。処理中・更新停止中は保存済みバッジを出さない。

## 3. 変更ファイル

- `src/main/java/jp/hanaawase/` のGameService、CardInputService、RoundDraftService、UpdateCoordinator、ReadinessGuard、CardInputController、GameSetupController、RoundCommitController、OperationStatusController。
- `src/main/resources/` のstartup.html、setup.html、fragments/card-review.html、saved-round.html、error.html、operation-status.html、card-input.js、css/common.css。得点計算はJavaに集約したまま。
- `src/test/java/` にSavedRoundMvcTestを新設。RoundCommitMvcTest・RoundCommitServiceTestを拡張。`src/test/distribution/` のDistributionBrowserIT・DistributionProcessIT・WindowsDistributionIT、`scripts/verify-ci-reports.ps1` を更新。
- [README](README.txt)、[利用ガイド](phase1-guide.md)、本報告、[STEP08総括](phase2-step08-results.md)、[最新状態](phase2-current-status.md)。削除なし。

## 4. 受け入れ条件・ケース対応

### 通常経路と保存値

配布JARの正式READY → S01で3人を登録し登録番号3・1・2の順に選択 → S02・S03 → S04 → S05 → S06。次回戦作成に依存しないよう、各配分は別々の試合の第1回戦とした。全件で画面と保存済みの札ID・枚数・札点・役内訳・役点・回戦得点を照合。再読込時はDBバイト列不変、旧S05は404。アプリ再起動後、新しいブラウザコンテキストで全件を再確認した。

| 配分 | A・B・Cの回戦得点 | 確認結果 |
|---|---|---|
| 基準回戦Q | +140、−135、−5 | A・Bを各14枚から16枚へ訂正。旧確認は409。札点88/83/93、役点90/0/40。赤短・藤島・表菅原／なし／雨島・桐島。連打と成功後の同一要求でも保存は1回 |
| ALL-A、ALL-B、ALL-C | 全札担当 +1116、他2人 各−558 | 48枚と0枚、札点264、役点470。16役のうち5役を加算対象外として残した |
| ZERO | 0、+55、−55 | 3人とも成立役なし。実POSTの303を確認してブラウザへ渡す応答を遮断。同一セッションの別タブからS01 → 手動照会 → S06へ復帰 |

S01の実担当者別通算平均はQ直後に140.0／−135.0／−5.0、5試合後に28.0／−16.0／−12.0。Web稼働中の同一DBへの別JVMのCLI更新は拒否、DB不変。通常の配布試験で外部要求0。従来の保存しない経路は試合7件・回戦と明細0件を別途検証する。

### 異常系と境界

| 条件 | 動作と証拠 |
|---|---|
| 入力不正・受付拒否 | CSRF、所有、旧版、余分な札、保留が空リストの旧確認を拒否。サーバー側の重複札も400。再表示で誤って確定させず訂正へ案内。未受付の取消と受付後の取消拒否を区別 |
| E08 | 保存直前の固定名変更は409。旧基準・入力を維持し自動更新を拒否。同じ番号が登録済みなら拒否後の読取りで検算し既存結果を案内。保存の再実行なし |
| 処理中 | 記録確定直前に停止させ、手動照会は処理中、後続送信は409。別セッションがS06を直接読んでも成功扱いしない |
| E07 | 結果挿入中の障害でrollback。入力を保持し、旧トークンは拒否。最新S05の新しいrevision・照会ID・トークンで明示再試行して1回保存 |
| 成功後の表示失敗 | 不正IDは400、不在は404。札マスタ・保存得点・役の不整合は503。表示再取得だけを案内し、保存状態を変えない。専用DBでマスタを戻してGETで復帰 |
| E09・記録不明 | UNKNOWNとCOMMITTED後の反映失敗を区別。更新・別所有・取消・再送を停止。S06の行だけから成否を推定しない。所有者以外や記録消失時は確認不能を案内。照会は手動限定 |

HTTP・HTMLの注入はRoundCommitMvcTest、読取りはSavedRoundMvcTest、DB境界はNewRoundRollbackTestとRoundCommitFailureTestを使用。ブラウザでは配布JARで応答遮断、専用Spring環境で結果の取得失敗と再取得を確認。危険な障害用の本番入口は設けていない。

## 5. 検証と証拠保存先

`build/phase2-verification/` 配下。試験の件数は同一テストの再実行を累算しない。

- `runs/20261213-171822-487-Focus` で4クラス138件合格。追加修正前の結果。
- `step08-c/20261213-221116-browser` は旧JAR更新・リソース等が合格したが、応答切断を含む新試験でエラー1件。原因調査と修正は第7節。修正後の `step08-c/20261213-222320-browser` はRoundCommitMvcTest 10件と配布JARの保存・再起動1件が合格。各回の対象は `command.log` と `maven.log` を参照。
- `step08-c/display-20261213-223107/` の `VerifyResults.java`、`versions.log`、`results.log`、各ブラウザのPNG。インストール済みChrome 158.0.8127.109・Edge 159.0.4402.55をそれぞれ専用プロファイルでヘッドレス実行。専用READY環境にQ・ALL-Aの確認済みNEWを準備し、S05からEnterで保存、S06で札IDを展開。768×800、1024×768、1280×800、1920×1080、1920幅で実ブラウザの200%（CSS幅960）を確認。255文字の固定名、役名と除外表示、負の符号、操作部44px以上、水平はみ出しなし。初回の全ページ撮影で200%画像が一部欠けたため、最終記録は表示範囲ごとに分割した。
- `runs/20261213-223228-125-All` は期限切れ定型文の確認で開始直後に中断。終了前の表示はRUNNINGのまま。プロセス・ロック解放を確認し `interruption.txt` に理由を記録した。合格件数に含めない。

最終 `powershell.exe -NoProfile -File .\scripts\verify.ps1 All` は `runs/20261213-223409-620-All/` で22:34:09～23:41:47、終了コード0・PASS。入力は `source.sha256`、コマンドと環境は `commands.log`・`environment.log`。終了後のCheckでもPASS・same inputs=True（`step08-c/final-check.log`）。

| 検証 | 合格数と内容 | 最終All内の証拠 |
|---|---|---|
| Maven通常・CIレポート検査 | 43スイート1,182件。失敗・エラー・スキップ各0。NewRound系141、RoundCommit系37、SavedRoundMvcTest 108を含む | `surefire-summary.log`、`surefire-reports/` |
| 配布・CIレポート検査 | 4スイート11件。失敗・エラー・スキップ各0。Java Playwright 1.58.0・Chromium 145.0.7632.6の4件、旧JAR更新・復元・異常DB・別JVMを含む | `failsafe-summary.log`、`failsafe-reports/`、`distribution-reports/` のround-results.txt、s06-*.png、browser-round-counts.txt、browser-network.txt、jar.sha256 |
| Phase1単独 | 62＋7,778＋164＝8,004件合格 | `phase1.log` |
| Node 22.22.0 | verify-data、verify-schemaとも終了コード0 | `node.log` |

Windowsは通常の全件探索で新規SavedRoundMvcTestを実行。正式READYを要するMVC試験はWindows側に置いた。Ubuntuは既存の対象一覧にあるRoundCommitServiceTestと配布対象のDistributionBrowserITに追加した検証を実行する構成。初回READY非対応の環境ではS05・S06の直接GETがS00へ戻ることを検証する。両OSのCIレポート検査で所有者限定の照会と配布ブラウザの新規ケースの欠落も検出する。

## 6. データ保全

DB・home・tmpを `build/tmp/junit/`、`build/tmp/step05-6/`、`build/tmp/verification/`、`build/step5-*/`、表示試験専用ディレクトリ等に分離。旧版・復元試験のDBとバックアップは試験用に生成したものだけを使用。実利用DB・home・バックアップ、通常開発起動を使用せず、強制ロック削除、恒久的な環境設定変更、Gitのcommit・push・resetなし。

23:42の `step08-c/release-check.log` で検証専用プロセス0、共通検証ロックなし。専用領域で作成したDB・ロック等209ファイルを読取り専用の排他的オープンで確認し、使用中0、SQLiteのjournal・wal・shm残存0。

## 7. 問題・未実施

- 切断後のタブで直ちに遷移・撮影すると、Chromiumの撮影失敗が元の例外を覆い、原因を特定できなかった。手動照会を同じセッションの別タブから行い、診断撮影の失敗は元例外に付記するよう修正。303、要求失敗の観測、照会ID一致、結果、再起動後の一致をすべて維持した。
- 期限切れの案内は要件書の定型文へ戻し、再開機能が準備中である旨はS01で別に案内する。
- Ubuntu実行・リモートActionsは今回未実施。実物札・実戦・独立手計算、別PC・最終配布・性能測定はSTEP10。正式な連続回戦、再開、代打、修正・削除のWeb操作はSTEP09。

## 8. STEP09への受渡し

[総括第8節](phase2-step08-results.md#8-step09への受渡し)に保存と起点保護の契約を集約した。S06の累計ボタンはS07の参照GETへ接続するまで無効のままとする。S09・S10実装時にS01と操作状況の準備中案内、再起動後の確認先を更新する。

## 9. 完了判定

**STEP08-C完了。** 通常S05からの保存、SQLiteからのS06再取得、失敗・停止時の案内、再起動後の一致、PC表示、最終回帰を確認した。担当範囲に未解決の重大な問題なし。STEP09は未着手。
