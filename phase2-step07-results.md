# Phase2 STEP07 成果報告

2026-12-13（JST）。**STEP07-A・B・C完了。STEP08へ進行可能。** 最終検証は `main 4e52da8` と07-C差分。計算・回戦保存・S06遷移は未着手。

## 1. 目的と実装範囲

STEP06で開始した試合について、3枠の実担当者と全48枚を確定前に確認し、訂正後も最新の確認だけを計算工程に渡せるようにした。

| 工程 | 実装と証拠 |
|---|---|
| [07-A](phase2-step07-a-results.md) | S02・S03の選択・解除、画像、IDと月別検証、Bの重複防止、補集合C、保留入力 |
| [07-B](phase2-step07-b-results.md) | S04でC確認、S05で3人確認。A/B訂正、D04の影響表示・取消・承認、C再算出・再確認 |
| [07-C](phase2-step07-c-results.md) | 担当者確認待ち、S01復帰・終了、EDIT取消、共通制御・同等札・受渡しの統合検証。問題の修正根拠とSTEP08の契約は同報告第7～8節 |

## 2. 完成した画面と状態

1. S01の試合開始から担当確認済み第1回戦NEWでS02へ。確認待ちNEWは固定の親枠、各枠の固定名・人物IDと無効化状態を表示し、同じ候補でも3人のPOST確認まで札入力を拒否する。
2. S02でA、S03でBを入力。画像とIDを同じ月内位置に表示し、BではAの札を選べない。各月1枚・3枚は編集中のまま保持し、0枚・2枚・4枚で進む。画面内選択だけでは通信しない。通常S02の履歴・再開・修正・代打は準備中の無効ボタン。通常NEWはS01への移動だけでは消えない。
3. S04で全48IDからA・Bを除いたCと実物を比較する。確認POST後のS05で3人分の月別内訳、画像・札ID・合計48枚を確認する。0枚の担当者も表示する。得点計算・保存ボタンは無効。
4. Aの集合変更で依存入力があればD04で影響を確認。取消は保留Aを維持し、承認時は直前のBから重複だけを外す。Aの順序差は変更に含めない。Bの実質変更も確認を無効にする。段階はNEW→A_VALID→B_VALID→C_CONFIRMED。保留があれば古い確認記録で進めない。
5. アプリ全体でNEW・EDITは各最大1件。同じ札入力・確認処理を利用し、EDIT中は起点NEWを凍結する。入れ子操作を拒否し、EDITの破棄確認と専用POSTの成功時だけ取消で解放する。起点の担当・札・確認・基準、保存済み回戦は維持する。

## 3. 主な変更と基盤の再利用

- `web/application` のCardInputService、CardSelection、InputModels、DraftStore、UpdateRejectedException、`web/controller` のCardInputController、GameSetupController、SecurityConfig、既存接続を使用するGameServiceの試合読取。
- `templates/` のfirst-round、fragments/card-review、participants、setup、startup、errorと `static/card-input.js`、common.css。詳細は各工程報告の変更ファイル参照。
- CardSelectionTest、CardInputServiceTest、CardCandidateExchangeTest、CardInputControlTest、RoundParticipantsTest、DistributionBrowserIT、DistributionResourcesIT、CIの対象定義。各工程の文書、最新状態。07-Cの削除なし。
- 正式ReadinessGuard、ValidatedDatabase、Spring Security、RoundDraftService、UpdateCoordinator、OperationSession、OperationTokens、OperationStoreを再利用した。更新は非待機の共通ロックで検証・反映・公開する。D04承認とC確認は入力用トークンを照合。純読取りGET・ブラウザ内選択は30分の期限を延長しない。通常失効・再起動後は旧フォームから復元しない。処理中・UNKNOWN・反映失敗で取消や期限整理による迂回はできない。
- 8テーブル、札マスタ、得点計算、共通DBロックの設計は維持。新規依存なし。Phase1計算は同等性のテストから呼んだ。

## 4. 受け入れ対応

[工程対応表14.5](phase2-design.md)と[テストケース](phase2-test-cases.md)に対するSTEP07範囲。工程横断のケースは後続の実行条件を分けた。

| 条件 | 確認した範囲 | 残る検証 |
|---|---|---|
| P2-T09～16 | 月別全384通り、重複・未知・改ざん、Q／SPLIT／ALL各枠、C確認、A/B訂正・確認の失効 | 08の保存直前検証・保存結果、09の正式EDIT |
| P2-T24・40 | 48画像の月・名前・ID、配布資源、欠落・破損・遮断時の停止と再取得、初回作成DBとの接続 | 09のS11と10の最終配布 |
| P2-T25～30・50～54・62 | 4ボタン、親、担当確認、同枠所属の例外、保留と読取り復帰、起点保護、取消・期限・旧タブ・別所有拒否 | 08の保存と解放、09の履歴・成績・再開・修正・削除・代打／復帰 |
| P2-T31～36 | S01～S05・D04、担当確認と取消のPC表示・操作・エラー。通し操作の入力部分 | 後続画面、10の性能・実戦・手計算・実機 |
| P2-T63～69 | CSRFと操作所有の分離、同時実行、未受付失効、rollback保持、UNKNOWN・反映失敗、再起動。既存STEP05・06も全回帰 | 08～09の保存系実操作、10の最終版停止・復旧 |
| P2-T70～72 | 11候補群の全置換と枠間分割・藤島／桐島をNEW・EDIT計204通りで検査。札点、全16役の成立・加算・除外、役点、得点が不変。ID自動補正なし | 08～09の保存ID、10の実物照合。画像上の該当0組を維持 |
| P2-T73～76 | A実質変更、重複0／1／複数／全、B奇数月保持、D04の全影響・取消・古い承認拒否、排他と分離 | 08の旧確認保存拒否、09の正式EDITからの結合 |

## 5. 最終検証とCI

Windows、JDK 21.0.13.1、Maven 3.9.11オフライン、Node 22.22.0。最終Allは2026-12-13 10:10～11:06。証拠は `build/phase2-verification/runs/20261213-101032-514-All/`。以前の試行・重点試験は合算しない。

| 区分 | 実行 | 成功 | 失敗・エラー・スキップ |
|---|---:|---:|---:|
| Maven通常36スイート | 896 | 896 | 0 |
| 配布4スイート（Playwright 2件を含む） | 9 | 9 | 0 |
| Phase1単独（62＋7,778＋164） | 8,004 | 8,004 | 0 |
| Nodeデータ・スキーマ | 2本 | 2本 | 0 |

Java Playwright 1.58.0／Chromium 145.0.7632.6で配布版の試合開始から確認と訂正、実Springのfixtureから担当確認・EDITを検証。配布ブラウザの外部要求0件。07-A・Bの表示記録に加え、07-CでChrome・Edgeの4幅と200%を検証した。追加証拠は `build/phase2-verification/step07-c/`。ローカルCIレポート検査と最終Checkの入力一致に合格。Windows CIは追加クラスを含め全件探索、Ubuntuは同等札を明示追加。UbuntuとリモートGitHub Actionsは今回未実施。

## 6. データ保全

試験用DB・home・一時領域を隔離。試合開始後の入力・確認・取消前後で専用DBのバイトが一致した。配布試験では試合7件に対して回戦・得点・取り札・役明細はすべて0件。実利用DB・利用管理記録・バックアップは試験対象外で変更なし。ロックの強制削除なし。

## 7. 未検証・申し送り

- STEP08は最新のdraftと専用保存トークンを照合し、両保留なし・担当確認・現revisionのC確認を検証する。S05表示値を信用せず、同一書込TXで競合・所属・札を再検証し、既存RoundInputとPhase1計算を使う。[受渡し詳細](phase2-step07-c-results.md#8-step08への受渡し)
- STEP09は新NEWの候補生成、正式なS09～S13、保存済み回戦からの編集開始・確定、起点の基準更新、S10復帰を結合する。前方確定なしでは後続回戦の担当者を自動確定しない。
- STEP10で実物の絵柄・5条件、実戦・手計算、性能、他PC・物理画面と最終配布を検証する。全76条件の最終合格は保留。既知の環境制約は[最新状態](phase2-current-status.md)参照。

## 8. 完了判定

依頼の完了条件1～7をS01～S05と訂正、8～10を分離・不正更新拒否・専用DB照合、11～13を全回帰・受渡し・3文書で確認した。STEP07の担当範囲で未解決の重大な問題はない。STEP08に進める。
