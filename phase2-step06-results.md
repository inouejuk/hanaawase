# Phase2 STEP06 プレイヤー管理・試合開始

## 範囲と実装

S00のREADYからS01、人物管理、試合開始、第1回戦のS02へ接続した。S09・S13の入口には準備中と表示する。S02は担当3人・親・試合番号・予定回戦数を表示する。未確定札はDBに保存しない。

| 変更ファイル・処理 | 役割 |
|---|---|
| GameService、GameSnapshot | 既存の登録・改名・無効化・開始をConnection引数付き処理へ抽出。CLIは自身のTX、Webは固定接続のBEGIN IMMEDIATEで利用する。一覧用playerSummariesは人物と確定成績、全進行中所属を同一読取りTXの2問合せで取得する。新規試合の基準は作成TX内でゲーム・所属／有効状態・確定回戦・結果・札・役・札マスタを安定順に取得し、長さ付きの列値からSHA-256を生成する。 |
| GameSetupService、RoundDraftService、FormStore、OperationTokens | setupに保持した選択順と回戦数、同じ改訂に束縛した確認フォーム、対象、世代、トークンを照合。操作結果の記録は既存OperationStoreを利用する。新NEWの公開は既存DraftStoreのreplaceNewで行う。未受付の明示取消では共通受付の中でトークンを再照合する。 |
| GameSetupController、OperationStatusController、WebControllerAdvice、SecurityConfig、StartupController、StartupView | 正式READYと既存CSRF前段の下でS01操作を利用する。未対応の更新は503。成功後は303で表示へ進み、直近の同一開始要求は作成済み試合を案内する。登録番号と所属試合を根拠にE21を表示する。 |
| setup.html、setup-confirm.html、setup.js、first-round.html、upcoming.html、startup.html、operation-status.html、error.html、common.css | 一覧部分取得、未送信の選択と回戦数の保持、名前の訂正、D03・D04、操作状況の手動照会、第1回戦への導線。 |
| GameSetupServiceTest、PlayerSummariesTest、WebReadinessIntegrationTest、DistributionBrowserIT、DistributionResourcesIT、ci.yml | 実SQLiteの業務結合・集計、実HTTP、配布JARと実ブラウザ。既存のREADY時未実装POSTの503を未実装のdraft保存で維持し、新しく開いた人物登録には不完全な要求の400を追加。Ubuntuに集計試験を追加し、正式READYを要する業務はWindowsで実行する。 |
| README.txt、phase1-guide.md、phase2-current-status.md | 利用開始方法、工程境界、引継ぎ状態を更新した。 |

SQLiteの版・8テーブル・札マスタ・得点計算・役判定・依存ライブラリの変更はない。

## 受け入れ条件と検証箇所

| 条件・ケース | STEP06で照合する動作と主な試験 |
|---|---|
| P2-T01～04、C01-01～03、C02～04 | 空一覧・全人物・未送信のC/A/Bと9回戦の保持は配布ブラウザ。PlayerSummariesTestは複数試合の確定担当、同点・0点、担当0件、正負のHALF_UP、固定名・個人成績との整合を検証する。S13実画面、Web回戦保存／修正／削除からの再集計は08～09。 |
| P2-T05～06・59～62、C05・06・59・60 | GameSetupServiceTestは名前の境界、無効ID、出場0件・複数試合への所属、選択からの1人除外を検証。ブラウザで改名エラー訂正・取消・無効化を操作。代打・元人物や全所属終了／削除による再保護はPhase1回帰と09のWeb結合を分担する。 |
| P2-T07～08・30・50・54、C07-01～02、C08-01～04、C50-01～02、C54 | 3/6/9/12回戦、選択順・親A、同一要求再送、旧改訂、D04同意／取消・旧参照、EDIT拒否。3人目の所属INSERT失敗をSQLite triggerで注入し、試合ごとrollbackし、旧NEW・選択を保持することを確認する。 |
| P2-T41・48～49・63～69、C64～69 | 二重開始、所有・30分期限、非待機・CSRF・トークン、結果記録と参照は新しい業務試験と既存のUpdateCoordinatorTest、DatabaseUpdateTest、HTTP・別JVM試験を併用。SQLiteが内部rollbackして外側で成否を確認できない場合はUNKNOWN、確定後の反映例外はCOMMITTEDを保持して更新停止。表示だけの失敗は配布ブラウザで303先のGETを遮断して確認する。 |
| P2-T31～32・37～47・55～58の基盤部分 | S01通常画面とS02受渡し、停止時拒否・再起動・CLIロック・復旧・既存配布検証。全業務画面、2台PC、実戦、実物札、最終版の性能／配布検証は担当後続工程で実施する。 |

## 検証と証拠

2026-12-12 JST、基準 `8f31da3` に対する作業差分。専用証拠領域は `build/phase2-verification/step06/`。最初のブラウザ試験では削除の説明文とボタンの文言が部分一致し、Playwrightが操作対象を特定できなかった。完全一致でボタンを操作するよう試験を修正した。

Windowsの先行全回帰ではSurefire 647件が成功した。配布テストは8件中7件成功、1件エラーだった。STEP06の一連の操作と操作セッション終了後、S00に戻るためのGETでWebプロセスへの接続が一度拒否された。ログからプロセス終了の原因は特定できなかった。同じJARで配布8件を再実行し、Playwright、別JVM、Windowsの終了・再起動を含めて全件成功した。失敗時のログとtraceは `first-final/`、再実行は `distribution-repeat.log` と `distribution-repeat-summary.log` に保存した。

複数タブの検証では、有効人物だけの一覧を再取得した際、別タブで無効化された選択者が一覧に現れず、ブラウザに残った以前の有効状態を表示し得ることが分かった。一覧取得の成功時に表示対象から有効状態を判定し直すよう修正した。選択者の名前と順序は維持する。このケースと、2試合に所属する人物への改名・削除POSTでE21と両試合番号を返すケースを配布ブラウザ試験に追加した。

17:55終了のオフライン `clean verify -Pdistribution` で、上記の複数タブ・直接POSTを含むSurefire 647件、Failsafe 8件が成功した（失敗・エラー・スキップ0）。`pre-display-verify.log` に保存した。その後の一覧読取り失敗の503・再読込導線、S01のPC内記録・人数表示も最終検証の対象とした。

最終ソースの表示確認は実機のChrome 158.0.8127.109・Edge 158.0.4370.61を専用プロファイルでheadless起動して行った。255文字の人物名を含むS01を768×800、1024×768、1280×800、1920×1080で表示し、1920幅ではブラウザ設定を200%にも切り替えた。両ブラウザで200%時の表示幅と文書幅はともに960 CSSピクセルだった。操作セッションの開始・終了、画面寸法、画像10枚は `final-visual.log`・`display-final-50d21ac9/` に記録した。

### 最終検証

2026-12-12 18:15 JST、Windows・JDK 21・Maven 3.9.11で `-o -Pdistribution clean verify` が成功した。変更したソース・テスト・CI設定27ファイルのSHA-256は `source.sha256`、最終配布JARのSHA-256は `9bb9ddd2198fe05474786c567b81fc7bfeccb2a2d282e0b1e360de647acc571d`。

| 検証 | 結果 | 証拠（専用証拠領域からの相対パス） |
|---|---|---|
| Windows Surefire 全31スイート | 647件すべて成功。失敗・エラー・スキップ0。STEP06の業務結合11件、集計2件を含む | `final.log`、`final-surefire-summary.log`、`final-surefire/` |
| Windows Failsafe 全4スイート | 8件すべて成功。失敗・エラー・スキップ0。配布JAR上のJava Playwright 1.58.0・固定Chromium 145.0.7632.6、別JVM、CLI排他、配布更新と再起動を含む | `final-failsafe-summary.log`、`final-failsafe/`、`final-distribution/` |
| Phase1単独 `build.ps1 -Verify` | 22:43 JST終了、8,004ケースすべて成功。役・回戦等62件、得点契約7,778件、SQLite・CLI結合164件。Maven内のPhase1検証とは別に実行 | `final-phase1.log` |
| Node 22.22.0 | データ検証とDBスキーマ検証の2スクリプトとも終了コード0。後者は12件成功。画面JSの構文確認も成功 | `final-node.log` |
| CI対象の照合 | リポジトリのCIレポート検査にWindowsの両XML集合が合格。Ubuntuの対象22スイートをソースと照合し、人物集計試験の指定を確認。リモート実行は次回のpush時 | `ci-suite-selection.log`、`final-surefire-summary.log`、`final-failsafe-summary.log` |

## データ保全と申し送り

テストは専用DB・home・tmpで実施した。Nodeのデータ検証・スキーマ検証にもSQLから新規生成したfixtureを渡した。更新試験の旧JARはSTEP05-5の `bc9c0f1` から作成した。

実利用DB `db/hanafuda_cards.db` の作業前後のSHA-256は `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`。Gitの基準コミットと同一の内容で、隣接するjournal・WAL・ロック等は0件。実利用home配下の `.hanaawase` は存在せず、利用管理記録と既存バックアップへの書込みも行っていない。確認値は `data-preservation.log` に記録した。

STEP07はS02のNEWから試合ID・第1回戦・担当者3人・予定回戦数・revision・baseSnapshotを引き継ぎ、A/Bの札選択、同月枚数検証、C補集合と確認を実装する。得点計算と回戦保存はSTEP08、試合再開・個人成績はSTEP09、2台PC・実物札・最終配布物での実戦検証はSTEP10で確認する。

基準コミットのWindows／UbuntuのActionsは成功した。過去のUbuntuブラウザ準備・強制終了試験、Windowsの日本語引数の障害と修正履歴はSTEP05-6成果報告の第7～8節にある。STEP06差分はローカル作業ツリーにあり、リモートCIは未実行。次回承認済みpush後にWindows全スイートとUbuntu対象スイートのJUnit XML・配布ログを確認する。[mainのActions](https://github.com/inouejuk/hanaawase/actions/runs/48490870483) · [STEP05-6の検証記録](phase2-step05-6-results.md)

## 工程判定

**STEP06完了。STEP07に着手できる。** S00からS01で人物を管理し、異なる3人・予定回戦数を指定して試合を1件作成し、第1回戦のS02へ進めることを配布JARで確認した。同一開始要求の再送、D04取消・承認、rollback、UNKNOWN、コミット後の反映失敗、表示の再取得は対応する試験に合格した。STEP07の開始点は担当者・親A・基準状態を持つ1件のNEW。STEP06差分のリモートCIと後続工程分の検証は上記の担当に引き継ぐ。
