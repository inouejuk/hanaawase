# Phase2 STEP09-E 成果報告書

2026年12月16日（JST）　回戦削除・欠番管理・試合状態の復元

## 1. 目的・範囲

[STEP09-Dの完了判定](phase2-step09-d-results.md)と前回の全回帰 `20261215-214634-986-All` の成功、着手時のCheckによる入力一致を確認した。[STEP08第8節](phase2-step08-results.md#8-step09への受渡し)、[要件](phase2-requirements.md)、[画面設計のS10・D04・D05・E07～09](phase2-screen-design.md)、[システム設計6.1.1・7.2・9.1～9.3・10・12・14.4](phase2-design.md)、[試験仕様](phase2-test-cases.md)に従い、確定済みの1回戦を履歴から削除し、欠番を埋めて再完了するまでを対象とした。試合全体の削除、強制終了、放棄、S13は追加していない。

## 2. 実装概要

- S10で保存済み回戦を選ぶと「この回戦を削除」からD05へ進める。試合・回戦、親、担当者、取り札・得点・役、復元できないこと、削除後の最小未登録番号と影響を示す。選択なし・保存済み0件では操作を無効化。読取り専用・EDIT中には削除リンクを出さない。
- 確認表示はGETの `/games/{id}/rounds/{number}/delete-confirmation`。更新は同じ回戦の `/delete` へのPOSTのみ。CSRF、ReadinessGuard、所有者・世代・revision・対象、DELETE_ROUND専用トークン・照会ID、明示確認を検証する。D04は入力番号が変わるか同枠の予定担当者を維持できない場合だけ表示し、同意を対象・起点・旧基準と影響に結び付ける。
- 共通更新ロック内の同一書込みTXで試合全体の基準、対象回戦、同じ試合のNEWの基準と同意を再確認する。Phase1の削除処理を共用し、既存の外部キーで対象の担当者別結果・札・役を削除する。試合状態を更新し、残る全回戦の検算、所属・試合属性と削除前後の影響を照合する。後続の回戦番号は詰めない。
- 同一試合のNEWを継続する場合だけ、書込み接続で更新後基準を取得・再検証し、Cの補集合と有効な確認を検査する。COMMIT観測、接続終了、操作記録確定後に同じロック内で基準とrevisionを更新する。継続不可なら同意済みの成功時だけ入力を破棄する。別試合の入力には触れない。失敗確定なら旧入力を維持し、結果不明や確定後の記録・反映失敗では更新を停止する。
- 成功後はS10を再取得し、未登録番号と親、再開または入力に戻る操作を示す。S01からの手動照会は履歴に戻る。GETや照会で新規入力は作らない。再開POSTでは既存の `nextRoundNo()` と `GameResumeService.prepare` を使い、前方の最大確定番号の実担当者を候補にする。前方に記録がなければ同枠所属者から選び、必要な3人の確認を経る。S01の個人別実績はplayer_id、累計と順位はseat_noに基づく。

## 3. 変更ファイル

| 種別 | 主なファイル |
|---|---|
| 業務・永続化 | 新規 `RoundDeleteService.java`、`RoundChange.java`。変更 `GameService.java`、`FormStore.java`、`OperationTokens.java`、`RoundDraftService.java`、`DraftStore.java`、`RoundEditStartService.java`、`EditCommitService.java` |
| Web | 新規 `RoundDeleteController.java`、`delete-round.html`。変更 `SecurityConfig.java`、`GameResultsController.java`、`GameSetupController.java`、`OperationStatusController.java`、`game-results.html`、`setup.html`、`operation-status.html` |
| 検証 | 新規 `DeleteRoundPersistenceTest.java`、`RoundDeleteServiceTest.java`、`RoundDeleteMvcTest.java`。変更 `DistributionBrowserIT.java`、`DistributionResourcesIT.java`、`scripts/ubuntu-suites.txt`、`scripts/verify-ci-reports.ps1` |
| 文書 | `README.txt`、`phase1-guide.md`、本報告、`phase2-current-status.md` |

着手時は `03be41b` と09-D作業差分。作業中にHEADが `f71e125` に移り、同コミットには09-EのGameService、DraftStore、FormStore、OperationTokens、RoundChange、RoundEditStartService、配布ブラウザ試験および上記新規テスト3本の初版が含まれた。検証対象はその後の未追跡ファイルも含む作業ツリー全体。今回の作業ではGitの履歴・ステージを操作せず、ソースの削除なし。

## 4. 受け入れ条件と試験

| 観点 | 証拠と判定対象 |
|---|---|
| P2-C04・22・23、61・62 | DeleteRoundPersistenceTest 15件。3・6・9・12回戦制、先頭・中間・末尾、複数欠番、全回戦削除、未確定順位と優勝解除、同枠の無効化済み代打、0出場時の平均・役履歴、所属保護、別試合と対象外明細を照合。回戦・担当者別結果・札・役・試合状態の5箇所で異常を注入し、外側のrollbackと余分な回戦消失の検出も確認。 |
| P2-C23・27・48・49・68 | RoundDeleteServiceTest 17件。番号維持、未確認・奇数枚の選択途中、代打・有効確認の維持と継続保存、別試合、D04の欠落・差替え、古い起点・DB、TX内の影響変化、基準取得・再照合の失敗、COMMIT応答喪失、記録・公開失敗、処理中の競合と再送。 |
| P2-C23・27・28・49・51 | RoundDeleteMvcTest 5件。GET拒否、取消、未受付失効、所有者、CSRF、項目改変、EDIT中拒否、D04の同意、応答喪失・照会と再送、全回戦削除後の第1回戦再開とB複数候補。 |
| 指定シナリオ | 配布JARの `packagedRoundDeletionAndRefill` で第1～4回戦確定後、第5回戦で3枚選択。D05・D04それぞれの取消では削除POSTが0件で札とDBが不変。第2回戦削除後のA/B/C累計は420／−405／−15。親Bの第2回戦を第1回戦のB担当者（登録番号1）で埋め、第5回戦は第4回戦の代打（登録番号4）が候補となることを確認した。 |
| 再完了・再起動 | 同じ配布試験で第6回戦まで確定し、代打を無効化後に第6回戦を削除。成功応答を遮断し、手動照会・進行中への復帰と所属制限の再適用を確認。再起動後も5回戦確定で、同枠の無効化済み所属者を確認して再完了。最終順位はB 441点、A 142点、C −583点。登録番号1と4の個人合計は−405点と846点。 |

## 5. 最終検証と証拠保存先

証拠の基点は `build/phase2-verification/`。時刻はJST。

- `step09-e/targeted-20261216-141952/` で配布用クリーンビルド、修正後のMVC 5件と上記Chromium試験1件に合格。`distribution-reports/round-delete.txt` とD04・D05の各4幅の画像を保存した。
- `step09-e/display-20261216-142748/` でChrome 159.0.8154.59、Edge 159.0.4402.55を隔離プロファイルで実行。D05・削除用D04・削除後S10を768／1024／1280／1920pxと200%で計30条件確認し、横幅・ボタン・キーボード操作・再開・DB照合に合格。補助コード、画面、ブラウザ版、測定結果は同ディレクトリに保存。
- [最終全回帰 20261216-142909-341-All](build/phase2-verification/runs/20261216-142909-341-All/) はWindowsで14:29:09～15:49:55に `powershell.exe -NoProfile -File .\scripts\verify.ps1 All` を実行し、終了コード0、PASS。Maven通常1,407件、配布15件（Playwright 1.58.0、Chromium 145.0.7632.6の8件を含む）、失敗・エラー・スキップ各0件。上記3クラスの計37件と当初の重点7クラス計72件を含む。両CIレポート検査、Phase1単独8,004件（62＋7,778＋164）、Nodeの `samples/verify-data.mjs`、`db/verify-schema.mjs` も合格した。
- 同ディレクトリの `source.sha256`、`environment.log`、`commands.log`、各工程ログ・要約、JUnit XML、`distribution-reports/round-delete.txt`、`d04-delete-*.png`、`d05-delete-*.png` を参照。最終JARでも削除、欠番補充、再起動、再完了を再確認した。終了後の `verify.ps1 Check` は直近AllのPASSと入力一致を確認した。

## 6. 実利用データ保全

試験の削除対象は各テストが作成した専用DBの回戦のみ。実利用DB・home・バックアップ、8テーブルの定義、札マスタ、得点計算と配布時の保存先は変更していない。検証時のhome、DB、一時ファイル、プロファイル、証拠は既存の `build/` 配下を使用した。

- 作業前後の `db/hanafuda_cards.db` のSHA-256は `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE` で一致。実利用homeのディレクトリ更新日時も不変。
- 最終JAR `target/hanaawase-1.0.0.jar` はSHA-256 `7D7348AE580052D9BA36917999BA563E36DDE91833E3EE7A3F46DF5F9770708C` で検証記録と一致。`release-check.log` で専用プロセス残存0件、共通検証ロックなし、検証領域566ディレクトリ内で照合したDB・ロック等1,949件の排他読取り不可0件を確認した。

## 7. 問題・解決・未実施

- 初回Focus（`20261216-061322-749-Focus`）は新規試験の内部型参照でコンパイル失敗。型名を明示して解決した。次のFocus（`20261216-061405-771-Focus`）は72件中1件失敗。GETで削除URLを開くと既存の `/games/**` が起動画面へ302転送した。削除は発生しなかった。専用の拒否応答を設け、405と `Allow: POST` を返す。期待値を維持し、対象MVCと全回帰で合格した。
- 最初の追加表示試験（`display-20261216-142603`）では再開後の札画像を取得中にブラウザを閉じ、サーバーにレスポンス出力例外が残った。試験側で画像の読込みと通信終了を待つよう修正し、再試験は30条件合格、サーバーのERROR記録0件。配布試験の削除・再起動ログでも同エラーは発生していない。
- STEP09-E範囲の未解決の不合格はない。今回はWindows上の検証。Ubuntu実行、実機2台・モバイル・OS再起動・電源断・実物札・実戦・性能の最終確認は未実施。詳細は[最新状態の継続管理表](phase2-current-status.md#残る検証と環境制限)を参照。

## 8. 次工程への申し送り

STEP09-FでS13の個人成績詳細・履歴統合と総合回帰を行う。S01とPhase1で確認した担当数・平均・成立役履歴の再取得、出場0件でも所属が残るケース、照会記録消失時の現在データ参照をS13でも確認する。STEP10で最終版の環境別検証と全受け入れ条件の判定を行う。作業ツリーの未追跡ファイルも引き継ぐこと。

## 9. 完了判定

**STEP09-E完了。** Web画面から1回戦の削除、最小欠番の再入力、再完了を確認した。指定の第5回戦の担当者候補、対象外データと入力の保護、試合状態・親・順位・所属制限の再判定、失敗時のrollbackと異常時の更新停止が担当範囲の受け入れ条件を満たす。STEP09-F以降は未着手。
