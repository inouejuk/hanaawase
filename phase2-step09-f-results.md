# Phase2 STEP09-F　個人成績・履歴・画面統合

## 1. 目的・範囲

2026年12月16日（JST）に開始。[A](phase2-step09-a-results.md)・[B](phase2-step09-b-results.md)・[C](phase2-step09-c-results.md)・[D](phase2-step09-d-results.md)・[E](phase2-step09-e-results.md)各第9節と09-E全回帰のPASS・着手前Checkの入力一致を確認した。対象は `main 5a8c68e` に未追跡ファイルを含む09-Fの差分を加えた作業ツリー。[要件](phase2-requirements.md)、[画面設計2・5～7章](phase2-screen-design.md)、[システム設計4～7・9・12・14章](phase2-design.md)、[テストケース](phase2-test-cases.md)に基づき、S13の実装とS00～S13の接続、STEP09の結合検証を行う。STEP10は対象外。

## 2. 実装概要・画面照合

| 画面 | 接続と確認点 |
|---|---|
| S00・S01 | 起動処理中・失敗時は正式な利用許可を待つ。S01の「保存した試合を再開」はS09の一覧・履歴にも使う。人物別・所属制限時の成績リンクを有効化。所有者には直近の人物管理・試合開始の照会先も表示する。 |
| S02～S05 | 通常の履歴・再開・修正・代打を維持。確定なしの履歴・修正、画像不備や確認前の進行禁止、EDITの入れ子禁止は意図した制限。NEW確定はS06、EDIT確定・取消は起点の入力か履歴に戻る。 |
| S06～S08 | S06で保存状態と試合の進行状態を区別。詳細から履歴へ戻ると同じ回戦を開く。累計から最小未登録番号へ進み、全予定回戦の確定時は最終順位を開く。S07・S08の名前から個人成績を参照して元の画面へ戻れる。 |
| S09・S10 | 別試合一覧への移動前に選んだ詳細を戻り先に保持。回戦表、登録者、詳細の名前を登録番号に対応付ける。保存済み0件や未選択時の修正・削除は禁止。第N回戦の詳細は `/games/{id}/history?round=N#round-N`。 |
| S11・S12 | 過去回戦の担当者訂正と、次の回戦の代打・復帰を区別。所属するだけでは出場にしない。確定までは予定担当者であり、未保存の予定を再起動時に復元しない。 |
| S13 | `GET /players/{id}/stats`。登録番号、現在名・有効状態、担当数、合計、平均、所属した試合、固定名、担当回戦と得点、役別成立・加算回数、各回戦の役・所定点・加算区分を表示。試合と回戦のリンクからS10を開く。戻り先は画面種別と数値IDに限定する。 |

S01の一覧は `playerSummaries(c, activeOnly)` を維持。S13は正式ReadinessGuardの下で、同一の読取りConnection・TXで `personalStats(c, playerId)` のPersonalStats・RoleCount・RoleHistoryと、参加試合ごとの既存 `history(c, id)` による取り札・得点・役の検算結果を使う。試合は開始日時・番号降順、回戦は番号昇順。得点はPhase1、平均の表示はS01と同じ整数合計と件数から小数1桁に四捨五入する。所属のみは担当なし。0枚でも実担当なら分母に含める。取得失敗・不整合を0点扱いしない。

S13はUpdateCoordinatorの公開済み状態を読み、所有者以外に照会IDを出さない。期限切れ・処理中・更新停止を区別し、参照で所有・期限・入力・基準・操作記録を更新しない。DB更新を伴わないので操作トークン発行、書込み競合比較、更新後基準の取得、COMMIT後のdraft反映は非該当。更新の入口・CSRF前段検証・同一TX・既存の結果記録と反映順序は維持。S01の未送信選択は同じタブのDOMだけに保持し、戻り時に開始フォームのID・改訂・世代・起動IDを照合する。旧版は再適用しない。

## 3. 主要変更ファイル

- 集計・入口は `GameService.java`、`GameSetupService.java`、新規 `PlayerHistory.java`、`GameSetupController.java`、`GameResultsController.java`、`RoundCommitController.java`。内部の旧案内は `ApplicationLifecycle.java` の文言だけ修正。
- 新規 `player-stats.html`。旧仮画面 `upcoming.html` を削除。setup・setup-confirm・game-results・saved-round・operation-status・errorの各テンプレート、`common.css`、`setup.js` を更新。
- 新規 `PlayerHistoryTest.java`、`PersonalStatsMvcTest.java`。既存 `PlayerSummariesTest.java`、`GameResultsMvcTest.java`、`DistributionBrowserIT.java`、`DistributionResourcesIT.java` と `scripts/ubuntu-suites.txt`、`scripts/verify-ci-reports.ps1` を更新。Ubuntu対象へ追加したのはOS非依存のPlayerHistoryTest。正式READYのMVC試験はWindows側で扱う。
- `README.txt`、`phase1-guide.md`、本報告、[総括・全76条件](phase2-step09-results.md)、[最新状態](phase2-current-status.md)。

## 4. 受け入れ条件とシナリオ

P2-C01～06・20・23・26・49～50・62・64・69に関連する集計・MVC試験では、人工集計の17.5点と5.0点、同名別ID、複数試合、無効・改名、未参加、担当0、平均0.0、負点、役の除外と消滅、ALL-A→ALL-B→削除の平均1116.0→−558.0→未算出を確認。Qを2回保存してBを交代した場合は枠A/B/Cが+280/−270/−10、Bの各担当者は1回ずつ−135。EDIT中の参照・他所有・更新停止・不正ID・保存役不整合も分けて検証した。

以下は [Windows 全回帰](build/phase2-verification/runs/20261216-230425-280-All/) の `DistributionBrowserIT` と `distribution-reports/` による照合。各番号は依頼の8シナリオに対応する。

| 番号 | 操作と結果 | 主な証拠 |
|---|---|---|
| 1 | 新規登録した3人を3・1・2の順で選択。Qを12回連続保存し、最終順位はA +1,680、C −60、B −1,620。S08から登録番号3のS13で12回・平均140.0・表菅原12回を確認してS08に復帰。 | `full-game.txt`、`packagedFullGameAndResume` |
| 2 | 別試合の1回戦を保存し、2回戦のB入力中に終了。同一の隔離homeでJARを再起動。入力切替の取消と再開、3人確認を経て第3回戦まで確定。未保存の札は復元されない。 | `full-game.txt`、`s09-d04-*.png` |
| 3 | 6回戦で枠Bを1→4→4→1→1→1と担当。枠は計−810、登録番号4の代打2回は計−270。別試合の+1,116を含む通算は3回・+846・平均282.0。所属だけの人も区別。 | `substitution.txt`、`round-edit.txt` |
| 4 | Aの札1・2・3を保留。修正取消、過去回戦のB担当者・配札変更、保留札と予定担当者を維持したNEWへの復帰と保存を確認。S10からの修正でも更新した詳細を再表示。 | `round-edit.txt`、`s10-after-edit-*.png` |
| 5 | 完了した6回戦の第3回戦を削除。欠番をALL-Bで再登録し再完了。優勝A→B、登録番号4の2試合合計は+846→+981→+2,097。別ケースで第2回戦を埋めても第5回戦の候補が第4回戦基準になることを確認。 | `round-edit.txt`、`round-delete.txt` |
| 6 | 同じdraftを2タブで開き、先行するA/B入力を送信。旧版のタブの更新は409。先行入力の48枚とDBバイトを照合。 | `full-game.txt`、`verifyStaleTabAndSaveFailures` |
| 7 | 同じ人物が2試合に所属。完了後の改名・無効化の許可、回戦削除後の進行中所属と両操作の禁止、再完了後の再許可を確認。無効化済みの同枠既存所属者の欠番担当も確認。 | `round-edit.txt`、`round-delete.txt` |
| 8 | 修正・削除の303を遮断し手動照会。隔離DBでテスト用トリガーによる失敗を注入し、E07（503）は入力保持と再確認、E09（409、UNKNOWN）は更新停止とS13参照を確認。再起動後は旧照会記録なし、S13は15回、試合3は確定0件。結果表示失敗は別途、専用Web試験環境でS06の取得を失敗させ、表示のみ再取得し保存済み操作の不変を確認。 | `full-game.txt`、`s13-unknown.png`、`confirmedNewFixtureSavesOnceAndOpensTheResultFromManualInquiry` |

## 5. 最終検証と証拠

- 12月16日17:21開始の [個別実行](build/phase2-verification/step09-f/targeted-20261216-172135/) は指示により中断。再開前に検証プロセスの終了と対象DB・ロックの解放を確認した。22:02開始の [再開後の対象試験](build/phase2-verification/step09-f/targeted-20261216-220243/) はXMLで通常24件、ブラウザ3件の失敗・エラーなし。個別起動のPowerShellが標準エラーのMockito警告を終了エラーとして扱い、実行コマンドは終了コード1。以降に戻り時の通信失敗処理と試験を追加したため、最終結果は次の全回帰で判定した。
- 12月16日23:04:25～23:58:20（JST）。`powershell.exe -NoProfile -File .\scripts\verify.ps1 All` は終了コード0・PASS。[証拠](build/phase2-verification/runs/20261216-230425-280-All/) の `source.sha256`、`environment.log`、`commands.log`、`status.txt` と各ログ・XMLを参照。Maven通常1,416件、配布15件（Playwright 1.58.0・固定Chromium 145.0.7632.6の8件を含む）、いずれも失敗・エラー・スキップ0。両CIレポート検査、Phase1単独8,004件（62＋7,778＋164）、Nodeの `samples/verify-data.mjs` と `db/verify-schema.mjs` が合格。終了後Checkは `Latest All PASS, same inputs=True`。
- 最終配布物は `target/hanaawase-1.0.0.jar`。SHA-256 は `98ad53de41ceaffe6a334b61e2160dfaa3b554e343a5137a2044eee162a62927`。
- 12月17日00:21～00:23（JST）の [表示・操作試験](build/phase2-verification/step09-f/display-20261217-002139/) は終了コード0。Windowsに導入済みのChrome 159.0.8154.59・Edge 159.0.4402.55を隔離したヘッドレスプロファイルで起動した。各ブラウザで上記JARを別プロセスとして起動し、S00～S13各1状態を768×800、1,024×768、1,280×800、1,920×1,080と200%（960×540 CSS px、DPR 2）で計140条件確認。255文字の名前、Enter・Spaceによる選択・3回戦保存と最終結果、S13平均140.0、S10の第2回戦への復帰を確認。画像読込み・横幅・主要操作領域の大きさと到達性に問題なし。ブラウザの外部向けプロキシを不通にし、アプリ画面から外部宛ての要求0件。証拠は `VerifyScreens.java`、`versions.log`、`results.log`、`jar.sha256`、両プロファイルの試験ディレクトリにあるPNGと起動・終了ログ。

## 6. データ保全

実利用DB・home・バックアップへの書込みなし。既存8表・札マスタ・得点計算・配布先・排他方式は不変。障害注入と回戦削除は試験専用のDBでのみ実施。専用home、tmp、ログ、ブラウザプロファイルは `build/` 以下。12月17日00:25の [終了確認](build/phase2-verification/runs/20261216-230425-280-All/release-check.log) で実利用DBのSHA-256は開始時と一致、homeの更新日時は12月13日06:24:11のまま。JARハッシュと [最終Check](build/phase2-verification/runs/20261216-230425-280-All/final-check.log) の入力一致、ステージ不変、検証用プロセス残存0、共通ロックなし。今回の専用568ディレクトリのDB・ロック関連1,846件を読取り専用で排他オープンし使用中0件。`release-directories.txt`、`release-files.txt` に範囲を記録。

## 7. 問題・未解決・未実施

- S01からの単純な画面移動では選択順・回戦数がサーバーに未送信の場合に失われる。選択が変わっているときは参照先をGETし、入力はタブ内で保持する。戻り時の一時的な503も版不一致と区別して再試行を案内する。配布試験で全人物表示のまま3→1→2、9回戦の選択を行い、戻りの503を注入した後に再試行して選択・順序・回戦数を確認した。ブラウザ終了・再読込後の未保存入力は復元しない。
- S06から履歴へ戻る際に別の回戦が選択され得たため、表示中の番号を明示した。S10からS09・S13への往復も回戦詳細へ戻ることを確認。準備中の個人成績リンクと旧利用ガイドの説明を置換。S00の「起動準備中」は起動状態の表示として維持した。
- [最初の表示確認](build/phase2-verification/step09-f/display-20261217-002015/) では試験が試合開始ボタン内のspanにEnterを送り、試合開始の確認画面で停止した。画像とログで対象を特定。補助コードの操作対象をbuttonに修正し、同一JARのまま両ブラウザで通過した。
- 09-Fの担当範囲に未解決の重大な問題なし。今回はUbuntu、リモートActions、別PC、実際の通信切断・OS再起動、実物札、実戦、独立手計算、最終性能測定を行っていない。今回の画面確認は代表状態の自動操作であり、全状態の実機手動検証は残る。

## 8. 次工程への申し送り

[STEP09総括第3・8節](phase2-step09-results.md)の76行を最終版の証拠と突き合わせる。現在値と過去の操作結果、枠別順位と本人の平均、所属と実担当を区別する。引継ぎ時は未追跡ファイルを含む作業ツリーを保全し、検証入力と照合する。Git履歴・ステージの変更、commit・pushは行っていない。

## 9. 完了判定

**STEP09-F完了。** 8シナリオと個人成績・履歴の一連の操作、最終全回帰、表示と終了確認に合格した。STEP10へ引渡し可能。STEP10には着手していない。
