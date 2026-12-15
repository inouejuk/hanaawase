# Phase2 STEP09-D　過去回戦の修正・修正保存

2026年12月15日（JST）。対象は `main 03be41b5e93b09366a05cb95e3db07252a42de22` と引継ぎ分を含む作業差分。検証対象は最終Allの `source.sha256` で特定する。

## 1. 目的・範囲

[STEP09-C完了](phase2-step09-c-results.md)と同工程の全回帰 `20261215-065056-745-All` のPASSを確認した。切替時のCheckは環境正常、前回Allとは入力差分あり。修正開始・保存・画面・試験の作業が進んでいたため、差分を引き継いで検証・補完した。

[STEP08第8節](phase2-step08-results.md#8-step09への受渡し)の「編集・削除」「起点の保護」、[要件P2-F11](phase2-requirements.md)、[画面設計6.3・7](phase2-screen-design.md)、[設計6.1.1・6.2・7.2・9・10・12・14.4](phase2-design.md)に従い、保存済みの1回戦を対象とする。削除・欠番復元、個人成績詳細画面は後続工程。

## 2. 実装概要

- S02の「修正」は現在の選択を保留してS11一覧へ進む。S10は選択した回戦の詳細からS11を開く。GETでEDITは作らない。担当者3人のPOSTで所有、世代、版、起点、対象、試合全体の基準、異なる3人の同枠所属を再確認する。無効化済みの既存所属者を扱い、新規所属・再有効化は行わない。
- `createEdit` で保存済みの札と訂正後の担当者を保持し、起点NEWのID・revision・旧基準を固定する。各枠は最大1件。EDIT中は起点の確定・変更・破棄や入れ子を拒否する。S02～S05で通常操作を隠し、専用POSTの取消でEDITだけを解放する。A変更はD04を経て重複分だけBから外し、Cと3人分を再確認する。
- S05の修正は `SAVE_EDIT` 専用トークンで受け付ける。CSRF前段、ReadinessGuard、UpdateCoordinatorの所有・期限・世代・対象・版・照会ID・同意の検証を経る。D04の影響を未受付トークンに結び、同意不足・古い同意を受付前に拒否する。同じ書込みTX内でも修正前後の実際の影響を照合する。
- `GameService.saveEditedRound(Connection, …)` は対象存在と全体基準を再検証し、同じ試合の起点にも一致を要求する。札ID・重複・月別枚数・補集合・48枚を検証し、既存の `saveRound(c, game, master, input, true)` で3人分の結果・札・役を置換して検算する。別接続での更新、独自の得点計算、DB構造やマスタの変更はない。
- 継続できる同一試合のNEWだけ更新TX内で次の基準と対象を検証し、確認済みの割当を再検査する。COMMIT観測、接続終了、結果と戻り先の記録を経て同じ更新ロック内で `applyNextBase`、確認版の整合、`releaseSaved`、公開を行う。保留札・予定担当者は維持し、別試合のNEWは基準・版も変えない。継続不可の場合は事前同意と成功の両方を条件に破棄する。
- rollbackでは入力と旧基準を維持する。対象消失を確認したときだけrollback・接続終了後に修正を中止する。UNKNOWN・コミット後の記録失敗や反映失敗では更新を停止する。照会は所有者の操作記録を読むだけで再計算・再保存しない。
- 通常応答、直近成功の同一再送、手動照会は記録したS02またはS10の対象詳細へ案内する。S02の起点が後で解放された場合や別編集で利用できない場合は、保存した回戦のS10詳細を案内する。S06・S07・S08・S10・S01の平均はSQLiteから再取得する。親は回戦番号、枠別累計はseat_no、個人成績はplayer_idを使う。

## 3. 変更ファイル

| 区分 | 主なファイル |
|---|---|
| 新規実装 | `RoundEditStartService.java`、`RoundEditStartController.java`、`EditCommitService.java`、`edit-rounds.html`、`edit-members.html` |
| 永続化・共通受付 | `GameService.java`、`CardInputService.java`、`CardSelection.java`、`DraftStore.java`、`FormStore.java`、`OperationStore.java`、`OperationTokens.java`、`RoundDraftService.java`、`SecurityConfig.java` |
| 画面・照会 | CardInput・GameResults・GameSetup・OperationStatus・RoundCommitの各Controller、`card-input.js`、first-round・card-review・game-list・game-results・saved-round・operation-status・errorの各テンプレート |
| 新規試験 | `RoundEditStartMvcTest.java`、`EditCommitMvcTest.java`、`EditCommitServiceTest.java`、`EditRoundPersistenceTest.java` |
| 既存回帰・検査 | `CardSelectionTest.java`、`DistributionBrowserIT.java`、`DistributionResourcesIT.java`、`scripts/ubuntu-suites.txt`、`scripts/verify-ci-reports.ps1` |
| 文書 | `README.txt`、`phase1-guide.md`、本報告、`phase2-current-status.md` |

ソース・固定fixture・文書の削除はない。検証用補助コードと記録はGit除外の `build/`、JARとコンパイル結果は `target/` に生成した。

## 4. 受け入れ条件とケース対応

[テストケース](phase2-test-cases.md)のうち今回の範囲を記す。

| ケース | 結果と証拠 |
|---|---|
| P2-C04・C17・C23-01・C62 | 完了試合の第1・第2・第3回戦をそれぞれQからALL-Bに修正。対象外の回戦は不変。累計はA −278、B +846、C −568点で優勝A→B。無効化済み同枠代打は1回平均1116.0点、元のBは2回計−270点。役の追加・消滅と表菅原の加算除外・復帰、固定名、親枠を検証。 |
| C23-04・C28・C51・C52 | S02の奇数枚保留とS10直接編集、取消、同一試合のNEW継続とその後の保存、別試合の不変、旧EDIT・旧起点・外部変更・二重送信・所有違い・CSRF不正・入れ子拒否、対象消失を検証。期限と全体停止には共通基盤の回帰も使用。 |
| C48・C49・C68 | 書込み5箇所と次の基準取得で故障を注入。未コミットの修正は同じ接続だけから見え、rollback後は元の状態に戻った。記録前の接続終了、公開前の競合拒否、結果不明、COMMIT後の記録失敗・公開失敗と更新停止を確認。POST応答切断と戻り先GET失敗を別々に試験。 |
| C52-01・C76 | 通常の回戦置換では最小未登録番号と所属は変わらないため、現基準と一致する継続不可の起点をfixtureで用意。D04未同意・旧同意・同意後の実影響変化とSQL失敗で保護し、成功時だけ破棄。S02の入力を作り直す場合はS09の該当試合から明示的な再開POSTを経て最新番号・3人確認へ進む。GETでは作り直さない。 |
| C70～76 | 同等候補102通りのEDIT保存で選択IDとPhase1得点・役を照合。未知・重複・奇数枚、Bの重複だけ解除、0枚、C再算出、画像エラーと再取得を確認。実物照合は未実施。 |

## 5. 検証と証拠保存先

以下のパスは `build/phase2-verification/` 配下。Windows 11、PowerShell 5.1、JDK 21.0.13.1、Maven 3.9.11、Node 22.22.0。既存の依存キャッシュと隔離したDB・home・tmpを使用した。

- 引継ぎ時点のコードをクリーンビルドした `step09-d/targeted-20261215-211317/` はMVC 10件・配布Chromium 2件合格。JARを別JVMで起動し、入力中に第1回戦のBを代打へ訂正してALL-Bに修正した。未保存の予定担当者と保留札3枚を維持したまま次回戦を保存した。試合終了後にS10から第3回戦をALL-Aに修正し、303応答を遮断して手動照会からS10詳細へ復帰した。再起動後にも累計 +698、+423、−1121点、優勝B→A、B担当の個人平均1116.0と−346.5点を確認。外部リクエスト0件。
- 補完後の `runs/20261215-212643-002-Focus/` は21:26:43～21:30:17にPASS。CardSelectionTest 20、EditCommitServiceTest 11、EditRoundPersistenceTest 114、RoundEditStartMvcTest 5、EditCommitMvcTest 6の計156件。失敗・エラー・スキップ0。
- `step09-d/display-20261215-214451/` の `VerifyRoundEdit.java`、`versions.log`、`results.log`、画像76枚。専用プロファイルのChrome 159.0.8154.59とEdge 159.0.4402.55で、S11一覧・担当者確認・S05修正・S10詳細を768×800、1024×768、1280×800、1920×1080、1920幅200%（CSS幅960）で確認。255文字の名前を含む計40条件で横はみ出しなし、検査した主要操作は44×44以上。両ブラウザで修正POSTの303後に戻り先のGETだけを切断。照会から元のNEWへ戻り、予定担当者と保留札を再表示・再読込でき、修正POSTは各1回だった。
- **最終全回帰** は `powershell.exe -NoProfile -File .\scripts\verify.ps1 All`。記録は [runs/20261215-214634-986-All](build/phase2-verification/runs/20261215-214634-986-All/)。21:46:34～22:36:42、終了コード0、`status.txt` はPASS。Maven通常1,370件、配布14件（Playwright 1.58.0・Chromium 145.0.7632.6の7件を含む）は失敗・エラー・スキップ0。両CIレポート検査、Phase1単独8,004件（62＋7,778＋164）、Nodeの `samples/verify-data.mjs` と `db/verify-schema.mjs` に合格した。証拠は同ディレクトリの `commands.log`、`environment.log`、`source.sha256`、各工程ログ・要約・JUnit XML、`distribution-reports/round-edit.txt`、`s11-*.png`、`s10-after-edit-*.png`。最終JARでも修正・照会・再起動を再確認した。

## 6. 実利用データ保全

`step09-d/before.log` と最終All先の `release-check.log`、`release-directories.txt`、`release-files.txt` を参照。実利用DB・home・バックアップに変更なし。`db/hanafuda_cards.db` の着手前・引継ぎ時・終了時のSHA-256は `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE` で一致。実利用homeのディレクトリ更新日時は12月13日06:24:11のまま。

終了後のCheckで直近AllがPASS、入力一致。JARのハッシュも配布試験時と一致した。共通検証ロックなし、検証プロセス残存0件。08:40以降にプロジェクト直下の隔離領域に作られた検証先565ディレクトリで、SQLite・ロック関連1,914件を読取り専用で排他オープンし、使用中0件。過去の別コピーや試験の副ファイルは削除していない。ステージ変更・コミット・プッシュは行っていない。

## 7. 問題・未解決・未実施

- 前セッションの `runs/20261215-084916-891-Focus` はAcceptedUpdateの型解決失敗。引継ぎ時には型を修飾済み。次の `084949-507-Focus` はログが途中で止まりRUNNINGのままだった。該当JVMなし、共通ロック取得可能を確認し、過去ログは書き換えていない。
- 前セッションの `step09-d/targeted-20261215-170520` はS11の競合時に409を期待した3件が503。次の `170923` では3件とも通り、JARのリネームで停止した。別コピー `build/d09/build/phase2-verification/step09-d/targeted-20261215-172729/` では17:32に配布ブラウザ2件が合格した。プロジェクト直下とソースが異なるため、別記録として扱う。旧版の障害原因はログだけで特定できない。現行は拒否時のHTTPステータスを維持し、再ビルド後に競合拒否と配布版を再検証した。
- 引継ぎ時にはD04照合が書込みTX内だけにあり、承認なしでも受付済みとなる余地があった。受付段階にも照合を加え、拒否時の版・トークン未消費とTX内の再照合を試験した。旧版のA奇数枚・B 0枚では未入力と見分けられずD04を省く場合があった。選択済み0枚を保持し、Aを1→2枚に訂正する例でD04とCの再検証を確認した。修正後に元NEWを破棄してから照会・再送すると消失した入力を案内する問題も、S10への案内と試験を追加して解消した。
- 今回の `runs/20261215-212336-860-Focus` は145件合格後に実行中のソース変更を検出しFAIL。変更を終えてから上記156件を再実行した。追加表示試験の初回 `display-20261215-214014` は連続キー入力でS05に到達できず、補助コードで各画面の到達と画像読込後のボタン有効化を確認してからEnterを送るようにした。
- Windowsのローカル検証。Ubuntu・リモートActions、実物札と実戦、別PC・OS再起動、実障害、最終環境の性能測定は今回未実施。ブラウザはヘッドレスの実測版。環境上の残件は[最新状態](phase2-current-status.md)のP2-V01～05を参照。

## 8. 次工程への申し送り

09-Eで削除・欠番・試合状態の復元を扱う。削除で実際に最小番号が変わるケースではD05と必要なD04、両基準の照合、成功後の起点破棄、明示的な再開と担当者確認を検証する。継続できる起点には同一TXで取得した基準だけを反映する。09-FはS13・履歴統合とSTEP09全体の回帰、STEP10は全76条件の最終確認を担当する。

## 9. 完了判定

**STEP09-D完了。** 対象回戦だけを既存の計算・検算で更新し、対象外の回戦、他試合、継続中の入力の保全を確認した。失敗時のrollback、結果不明・コミット後の異常時の更新停止、通常時と応答中断後の復帰、再起動後の整合性を確認した。今回の担当範囲に未解決の不合格はない。STEP09-E以降は未着手。
