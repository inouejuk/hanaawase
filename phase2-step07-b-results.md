# Phase2 STEP07-B 成果報告

2026-12-13（日本時間）。基準は `main 103d10caac294b3128de9931e926cbf17d450ff8` と今回の作業差分。開始時の作業ツリーは変更なし。

## 1. 目的・範囲

[07-A](phase2-step07-a-results.md) の入力にS04のC確認、S05の全体確認、A・Bの訂正とD04を接続した。[要件](phase2-requirements.md) P2-F04a・06・07、[画面設計](phase2-screen-design.md) 5.4～5.5・7.2、[システム設計](phase2-design.md) 5.2・6.1.1・6.2～6.2.1・9.1に従った。NEWとEDITは同じ処理を使う。得点計算・回戦保存の入口は未実装と明記した無効ボタンで、保存POSTは許可していない。

## 2. 実装概要

| 操作 | Java側の判定と反映 |
|---|---|
| S04 `GET /drafts/{id}/c` | B_VALID以降で保留なし。マスタで個人内・枠間の重複と未知IDを拒否し、全48IDからA・Bを除いてCを導出。合計48枚と各人各月0・2・4枚を表示前に検証。Cは表示専用。 |
| S04で実物と一致 | `POST /drafts/{id}/confirm-c` に確認の意思と現フォームを送る。CのIDは受け付けない。再検証後にC_CONFIRMEDと共通制御で進んだrevisionを記録し、303でS05へ移動する。 |
| S05 `GET /drafts/{id}/confirm` | 担当者確認済み、両保留なし、C_CONFIRMEDかつconfirmedRevision一致を要求し、再度配分を検証する。0枚の人も表示し、札のある月は画像・ID・枚数、0枚の月は一覧で確認できる。 |
| Aを訂正 | 反映済みと同じ集合なら順序を変えず保留差分を解消する。既存B・C・有効な確認を維持し、D04は出さない。実質変更でB入力やCがある場合は新Aを保留し、D04にAの追加・解除、Bから外す札・残す札、各枚数と暫定Cの枚数、再確認の必要を表示する。 |
| D04取消 | 設計5.2に従い更新要求を送らずS02へ戻り、保留Aを再表示する。反映済みA・旧B・旧C・確認記録・DBは維持。ダイアログを閉じるだけでは同じ改訂に対する別タブの確認フォームは変わらない。再編集の送信、再提示のための入力受付や世代更新の後は以前の承認を拒否する。 |
| D04承認 | `selection` で承認だけを受ける。共通ロック内で現draftの保留Aを再検証し、旧B（編集中なら直前の保留B）から新Aと同一IDの札だけを除く。Aから外れた札はBに追加しない。新A・残ったBから暫定Cを再算出し、確認を無効化してA_VALIDに戻す。S03への遷移を決め、一体の状態を公開してからロックを解放する。 |
| Bを訂正 | 1・3枚の月は選択を維持し、該当月と訂正方法を表示。0枚は有効。正常なBでのみ補集合を計算しS04へ進む。実質変更ならB_VALIDから再確認、順序差だけなら既存の有効確認を保持する。 |
| 入力異常 | Aの未知・重複IDは整数列を保留し、画面では選べる札と入力エラーを示す。整数に変換できない値や上限超過は拒否し、直前の選択を保留する。月別奇数も反映しない。保留中は反映済み配分と確認記録を維持し、後続の確認を拒否。元の集合に戻ったときだけ同じ配分の有効確認を最新revisionに対応付ける。 |

HTTPはSpring SecurityのCSRF検証後に正式ReadinessGuard、RoundDraftService、UpdateCoordinatorを通す。通常のA/B選択は07-Aのメモリ内更新契約を継続する。D04とC確認では既存OperationTokensを使用する。発行対象は同じrevisionで両立しない「依存入力のある検証済み保留A」と「保留なしの検証済みC」。所有、起動ID、世代、draftId、対象試合・回戦、revision、段階、処理状態を再検証する。この版の不変な入力と確認記録から影響を再計算するため、解除札・枚数の申告は受け付けない。待機中のロック保持はない。

## 3. 変更ファイル

- Javaは `web/application/{CardInputService,CardSelection,DraftStore,InputModels}.java`、`web/controller/CardInputController.java`、`web/config/SecurityConfig.java`。
- `src/main/resources/templates/fragments/card-review.html` を新設し、`templates/{first-round,startup}.html`、`static/card-input.js`、`static/css/common.css` を更新。
- 既存の `CardSelectionTest`、`CardInputServiceTest`、`DistributionBrowserIT`、`DistributionResourcesIT` を拡張。S04の仮表示にあったフォーム不在の検査は、札欄のフォーム不在、確認専用フォームの札入力禁止、C改ざんPOST拒否として検証する。
- `README.txt`、`phase1-guide.md`、本書、[最新状態](phase2-current-status.md)。管理対象ファイルの削除、新規依存、テーブル・札マスタ・Phase1計算の変更なし。

## 4. 受け入れ条件とケース対応

[テストケース](phase2-test-cases.md)の07-B対象。複数工程にまたがる保存・正式修正・実物確認は第7節に区別する。

| ケース | 検証内容 |
|---|---|
| P2-C13～16 | Qは各16枚、Cは33～48。SPLITはCが空。ALL-A／B／Cを別試合で確認。月別と画像ID、直接編集不可、C改ざん・確認省略・旧フォーム・直接保存の拒否。Bを5・6へ変更したNではCに7・8が戻り44枚。 |
| P2-C70～72 | 既存Phase1CandidateExchangeTestの全候補交換と島役102件、重複・未知・欠落・月別検証。候補ID 3と4、7と8の実際の交換は変更。現行画像を自動で同等扱いせず、実物の5条件と枚数が一致する場合のみID差の訂正不要と案内。ブラウザ画像遮断・再取得、同梱画像欠落／破損の停止。 |
| P2-C73～75 | NEW・EDITでM0／M1／M2／M3／MALL／MREMOVEのD04表示、取消・承認と全IDを照合。M1は6を保持後6・8、M3は7・8・10を保持後7・8・10・12へ訂正。MODD3は実際にBからAへ戻り5・6・7を維持し、8の追加まで進行拒否。Aを空にしてもBは5～8のまま、続いてAを5～8にするとBは0枚。 |
| P2-C76 | 承認前、照合後、反映・遷移決定後の公開直前でラッチを使い、他の読取りには元のdraftだけが見え、並行更新はBUSYになることを検査。新A・旧B・世代・改訂・所有・期限が異なる要求を拒否。EDITの変更中も起点NEWを改訂・確認・基準ごと比較する。 |
| P2-C31・32の画面部分 | S04・S05・D04の操作、札表示、拡大時の配置、取消後のフォーカスを検証。 |

## 5. 検証と証拠

Windows、Microsoft JDK 21.0.13.1、Maven 3.9.11オフライン、Node 22.22.0。時刻は12月13日JST。表のパスは `build/phase2-verification/` からの相対パス。途中の実行は最終結果に加算しない。

| 時刻 | 対象と結果 | 証拠 |
|---|---|---|
| 開始時 | Checkで直近のAllがPASS、入力一致。07-A時点の検証記録 | `runs/20261213-005658-219-All/` |
| 06:43～06:45 | 既存の入力・同等札候補の重点回帰123件合格 | `runs/20261213-064353-543-Focus/` |
| 06:45～06:50 | 先行配布試験でPlaywright 1.58.0・Chromium 145.0.7632.6によるNEW、実Springのテスト用EDIT、同梱資源の3件合格。確認記録の保留時の扱いと追加検査は以後の版で検証 | `step07-b/browser-20261213-064552/` のmaven.log、source.sha256、各reports。クリーン前の出力ディレクトリに残る他試験は対象外 |
| 06:50～06:55 | CardSelectionTest 18、CardInputServiceTest 11、RoundDraftServiceTest 48、Phase1CandidateExchangeTest 102、計179件合格 | `runs/20261213-065037-331-Focus/` |
| 06:56～06:58 | Chrome 158.0.8127.109・Edge 159.0.4402.55。専用プロファイル、255文字名、S04／S05／D04、768×800・1024×768・1280×800・1920×1080、1920で200%。横はみ出しなし、44px操作領域、画像と月内配置、S05は768と拡大時に縦並び、他は3列。取消後のフォーカス・再承認・DB一致を確認 | `step07-b/VerifyDisplay.java`、`step07-b/display-20261213-065653/` のversions.log、display.log、source.sha256、画面30枚 |
| 06:58～07:13 | 最初のAllは実行環境再起動でDatabaseUsagePreparationTestの途中で中断。16スイート316件のXMLを退避。Java終了・共通ロック解放とCheckで入力一致を確認。元のRUNNING記録は合格に含めない | `runs/20261213-065832-014-All/` のinterruption.log、surefire-reports-interrupted、maven.log |
| 07:14～08:05 | **最終All合格**。同じ入力でクリーンビルドから再実行。通常回帰676件、配布9件とも失敗・エラー・スキップ0。CIレポート検査合格。Phase1単独62＋7,778＋164＝8,004件、Nodeのデータ・スキーマ検証2本合格 | `runs/20261213-071420-431-All/` のstatus.txt、environment.log、commands.log、source.sha256、各summary・reports、phase1.log、node.log |

最終版の配布JARは `target/hanaawase-1.0.0.jar`。SHA-256は `dfd223394d7d02df815b3f4a38b9a300de3611c23bbbf735aa554b10e823092a`。最終Allの `distribution-reports/` に `d04-m1.png`、`s03-edit-modd3.png`、`s04-q-*.png`、`s05-q-*.png`、ブラウザの版と外部要求0件の記録がある。終了後のCheckは最新AllのPASSと入力一致を確認。追加でNodeの `--check` によるcard-input.js構文検査も合格。

## 6. 実利用データ保全

テスト用DB・home・一時領域は `build/tmp/`、`build/phase2-verification/`、既存のPhase1隔離領域を使用。業務画面では固定ValidatedDatabaseの同一接続・読取TXで試合・枠別担当者・札マスタを取得し、接続終了後に入力を検証する。札はメモリ内だけで変更し、既存baseSnapshotを維持する。回戦書込み、競合比較、nextBaseSnapshot取得、COMMIT観測と操作結果記録、個人／枠別成績集計は今回の対象外。専用DBは試合開始後から確認・訂正の前後で全バイトを比較した。実利用home・バックアップへの書込みと環境設定の永続変更は行っていない。

`db/hanafuda_cards.db` のSHA-256は確認前後とも `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`。付随ファイルの増加なし。実利用homeの `.hanaawase` は既存で、存在確認に限定した。最終実行後は専用Java・Chromium子プロセスの残存なし、共通検証ロック解放済み。証拠は `build/phase2-verification/step07-b/{before,after,final-check}.log`。

## 7. 問題・未解決・未実施

- Chromeの先行測定（`step07-b/display-20261213-065554/`）ではS05のDOM生成直後に読込中の画像を測り、検査が停止した。接続を閉じた時点で配信中だった画像の応答エラーも記録された。測定側で読込み終了を待ち、枚数・画像の自然幅・表示幅を個別に検査した再実行では両ブラウザで完走した。配布試験でも読込終了後に検査する。画像欠落時の進行停止条件は維持した。
- 同等札は現行48画像の該当0組という設計判断を維持した。実物の絵柄照合（P2-C72-01）、実戦、物理画面、他PC、モバイル、全体性能20回とp95の判定は未実施。STEP10で対象環境・実物を用いて確認する。今回のChrome・Edgeはヘッドレス実測版で、別の固定候補版、Ubuntu・リモートCIの合格は推定しない。
- STEP08の保存時再検証と保存結果、STEP09の保存済み回戦からの正式なEDIT開始・取消・確定・再開は未実装、該当する結合試験は未実施。

## 8. 次工程への申し送り

07-Cで共通制御との統合検証とSTEP08への接続を扱う。保留なし・担当確認・C_CONFIRMED・confirmedRevision一致と最新の48枚再検証を組み合わせる。入力用トークンは保存に流用しない。処理中、旧承認、競合、rollback、UNKNOWN、反映失敗の既存契約を維持する。今回の変更に07-C以降の実装は含まない。

## 9. 完了判定

**STEP07-Bの範囲で完了。** S04・S05、A/B訂正、非重複札の維持、D04、保留中の進行拒否、確認とrevisionの対応、NEW・EDIT分離を確認した。07-Bを阻害する未解決事項はない。07-C以降は未着手。
