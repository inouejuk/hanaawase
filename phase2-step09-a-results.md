# Phase2 STEP09-A　累計得点・順位・回戦履歴・最終結果

## 1. 目的・範囲

保存済みの試合をS06からたどり、枠別の得点・順位、各回戦の実担当者、最終結果を確認する。対象はS07、S08、S10の参照部分。STEP09は[設計14.4](phase2-design.md)のA～Fに分ける。今回は次回戦の作成・再開・代打・修正・削除・個人成績の詳細を含まない。

## 2. 実装概要

- S06の「累計得点を見る」からS07へ。確定数／予定数、進行状態、枠別順位・得点、所属者と担当回戦、回戦別得点、親と次の親枠を表示する。順位順、同順位はA・B・C順。未確定0回戦は合計0点・順位未確定。確定済みの0点、未登録（後続の確定回戦があれば欠番）を区別する。
- S07から全番号確定時だけS08へ。優勝した全枠を示す。進行中の試合の最終結果URLは303でS07へ戻す。新しい試合のリンクはS01を開くだけで試合を作成しない。
- S10は回戦番号順の実担当者・得点、その時点の累計・順位、交代経過を表示する。各画面の確定回戦番号から既存S06で札ID・札点・役と加算区分を確認できる。人物名は参加時の固定名で登録番号を併記する。所属だけの人物は担当なしとし、交代に数えない。
- 正式ReadinessGuardの下で1要求につき1つの読取りTXを使用。`GameService.history(c, gameId)` とCLIのsummaryが同じ処理で試合状態・保存内容を検証する。`game(c,id)` と `round(c,game,no)` の結果からseat_no単位で集計し、確定回戦ごとの順位を同じ走査で取得。親は `RoundView.dealer()` と `Game.nextDealer()` を使用する。集計の永続化、キャッシュ、依存追加なし。
- GETは所有取得・操作期限延長・トークン発行・draftや操作記録の更新を行わない。更新用の受付・CSRF付きPOST・書込みTX・nextBaseSnapshot・COMMIT後反映は対象外。処理中・復旧停止中も記録の参照だけを許可し、行の有無だけで成否を判断しない。取得失敗は対象の試合番号と再表示を案内する。

## 3. 変更ファイル

- `GameService.java`、新規 `GameResultsController.java` と `game-results.html`、`saved-round.html`、`fragments/common.html`、`common.css`、`error.html`、`startup.html`、`operation-status.html`。
- 新規 `GameHistoryTest.java`、`GameResultsMvcTest.java`、配布の `DistributionBrowserIT.java` と `DistributionResourcesIT.java`、`scripts/ubuntu-suites.txt` と `scripts/verify-ci-reports.ps1`。正式READYのMVCは従来どおりWindows対象。共通の集計試験をUbuntu対象にも登録し、CIで同一TX・Windows参照不変・ブラウザ試験の欠落を検出する。
- 開発方針と採用ルールの工程表、設計14.4、テストケースの工程対応、README、利用ガイド、本報告と[最新状態](phase2-current-status.md)。機能要件・受け入れ条件の変更なし。削除ファイルなし。

## 4. 受け入れ条件と試験の対応

[テストケース](phase2-test-cases.md)のうち09-Aが担当する範囲。判定は第5節の最終実行を参照。

| 対象 | 主な試験と確認点 |
|---|---|
| P2-C20-01～02、C22-01～02 | GameHistoryTestでCLI・途中集計との一致、同一TX・別接続の可視性、同着。GameResultsMvcTestでQの1回・複数回、3/6/9/12、順位1・1・3と全枠1位、0点と0件、未出場・代打・復帰、欠番、最終結果への分岐。個人成績の照合は09-F、削除操作による再判定は09-E |
| C21、C26、T05～06 | 最小未登録番号と固定親、実担当と改名後も維持する固定名、回戦別の詳細、保留Aを含むNEW・DB不変。候補と次回戦開始は09-B、S02からの未送信入力保持と復帰は画面統合で結合確認 |
| T30～32、T48～54の参照部分 | 不正ID 400・対象なし404・不整合503、no-store、READY外の拒否、CSRFなし／ありの未実装POST拒否、処理中・復旧停止中・別セッションからの読取り。配布ブラウザで再起動、別タブ、長い名前と同着、編集取消の既存戻り先を確認 |

## 5. 検証と証拠保存先

2026-12-14（JST）、Windows、`main d3f166c` ＋09-A作業差分。以下の証拠は `build/phase2-verification/` 配下。検証開始前のCheckは前回08-CのAllと入力一致。以下の再実行を過去の件数に加算しない。

- `runs/20261214-000744-544-Focus/` は123件中6件失敗（第7節。S06既存108件は合格）。失敗時のHTML断片は `step09-a/initial-mvc.txt`。修正と試験追加後の `runs/20261214-001203-138-Focus/` はGameHistoryTest 3件、GameResultsMvcTest 13件が全件合格。失敗・エラー・スキップ各0。
- `step09-a/display-20261214-001518/` の `VerifyHistory.java`、`versions.log`、`results.log`、画面画像56枚。専用Spring環境でChrome 158.0.8127.109とEdge 159.0.4402.55を各専用プロファイルでヘッドレス実行。QのS07、全札集中を順に3回・B交代のS08とS10を768×800、1024×768、1280×800、1920×1080と1920幅の200%（CSS幅960）で確認。計30通りで横はみ出しなし、主要操作44×44以上。255文字の固定名、Enterでの遷移、S06の交代後の親、参照前後のDBバイト一致も確認。初回 `display-20261214-001418` の後、長い名前の横で回戦リンクを上揃えにし、登録番号の折返しを調整して再実行した。

最終 `powershell.exe -NoProfile -File .\scripts\verify.ps1 All` は00:16:05～01:22:26、終了コード0、PASS。証拠は `runs/20261214-001605-660-All/` の `source.sha256`、`environment.log`、`commands.log`、`status.txt` と以下の各ログ。終了後のCheckでPASS・same inputs=True（`step09-a/final-check.log`）。

| 検証 | 合格数・確認内容 | 最終Allの証拠 |
|---|---|---|
| Maven通常・CIレポート検査 | 45スイート1,198件。失敗・エラー・スキップ各0 | surefire-summary.log、surefire-reports/ |
| 配布・CIレポート検査 | 4スイート11件。失敗・エラー・スキップ各0。Playwright 1.58.0／Chromium 145.0.7632.6の4件を含む | failsafe-summary.log、failsafe-reports/、distribution-reports/ |
| Phase1単独 | 62＋7,778＋164＝8,004件合格 | phase1.log |
| Node 22.22.0 | verify-data、verify-schemaとも終了コード0 | node.log |

配布JAR `target/hanaawase-1.0.0.jar` は `distribution-reports/jar.sha256` と一致。`round-results.txt` に保存と再起動後のS06の5配分、QのS07・S10両表を記録。A +140点、C -5点、B -135点の順位と回戦別A・B・C順が一致した。別途、配布試験内の専用Spring環境で3枠同着・交代・復帰、別タブ参照のNEW不変、既存EDIT取消後のS10を確認。画像は同じ配布レポートの `s07-tie-*.png`、`s08-tie-*.png`、`s10-tie-*.png`。

## 6. 実利用データ保全

検証用のDB・home・tmp・ログは既存の専用領域を使用。実利用DB・home・バックアップや通常の開発起動は使用していない。既存8テーブル・user_version=1、札マスタ、CLI公開契約を維持。環境の恒久変更、ロック強制削除、commit・push・resetなし。

01:22の `step09-a/release-check.log` で共通検証ロックなし、今回のJava・javac・Chromium headless shell残存0。記載の専用領域でDB・ロック等316ファイルを読取り専用の排他的オープンで検査し、使用中0。唯一の `.db-wal` はWebReadinessIntegrationTestの異常系が保存を要求する27バイトの文字列と一致したため保持した。

## 7. 問題・未実施

初回FocusではHTMLの回戦表で、確定済みの行も未登録と表示された。式 `rounds[n]` で整数の回戦番号をキーにした値を取得できず、モデルの集計が正しくても詳細リンクと得点が消えた。Java側で全予定番号に対応する回戦・途中順位・欠番の行を組み立て、テンプレートはその行を直接表示するよう修正した。再発防止に各確定番号のリンク、交代前後の名前、保存済み0点と未登録の区別を検査する。

UbuntuとリモートActionsは未実施。ローカルChrome・Edgeの実測版はテスト第2章の固定候補と異なる。空状態・処理中・障害時の全組合せを両製品で撮影する検証、実機の手動操作、別PC、実物札・実戦・独立手計算、最終配布・性能測定はSTEP10で確認する。

## 8. 次工程への申し送り

- 参照は `GET /games/{g}/summary`、`/games/{g}/history`、`/games/{g}/final` と既存 `/games/{g}/rounds/{r}`。履歴の `summary` は試合全体、`standingsByRound` は確定番号をキーにA・B・C順。番号の存在と次回戦は `Game.nextRoundNo()` を含む最新状態で判断する。
- 09-BはS07の無効ボタンとS09を、設計の次回戦・再開POSTに接続する。参照時の値でNEWを作らず、受付時に最新の試合・最小未登録番号・前方直近の担当者・所属・基準を同一読取りTXで取得する。既存NEWとEDIT、D04と準備成功後の置換は[STEP08総括第8節](phase2-step08-results.md)に従う。
- 09-Cの交代、09-Dの修正、09-Eの削除は共通更新受付を使用する。S10の選択回戦と戻り先を結び、同一書込みTXでの競合比較・更新・継続時の基準取得と成功後の反映を守る。削除で試合が進行中に戻った場合はS07の欠番と再開導線を確認する。09-Fで個人成績・履歴と全画面を結合し、枠別と個人別を照合する。

## 9. 完了判定

**STEP09-A完了。** S06から累計・順位、保存済み回戦の詳細と最終結果へ進める。参照の不変性とPhase1一致、最終回帰、検証環境の解放を確認した。担当範囲に重大な未解決事項なし。STEP09-B以降は未着手。
