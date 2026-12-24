# 「花札」STEP10-D　不具合修正・最終回帰・MVP完成判定

**STEP10進行中・MVP完成判定保留**　2026年12月24日 JST

## 1. 対象と判定基準

正式名称は「花札」、副題は「花札の得点と記録」。[工程指示](phase2-step10-d-codex.md)、[要件§8](phase2-requirements.md)、[画面§9](phase2-screen-design.md)、[設計§13～14](phase2-design.md)、[試験§1～7](phase2-test-cases.md)に従い、[Aの計画](phase2-step10-a-results.md)、[Bの実測](phase2-step10-b-results.md)、[Cの実機準備と修正](phase2-step10-c-results.md)を照合した。全76条件の有効な証拠と利用を妨げる問題の解消が完成条件。利用者指定の手順3～7、採用役・試合終了条件の変更、Phase3、公開は範囲外。

証拠の基点を [D](build/phase2-verification/step10-d/20261224-0645/)、共通検証を [All](build/phase2-verification/runs/20261224-073414-223-All/) と表記する。実測日時・パスは各ログを参照。生成物はGit管理外。

| 対象 | 版と確認方法 |
|---|---|
| Dのソース | 開始時は `main 7fae17b77a7c24f81a74d500d9b900ebdddd416d` で差分なし。検証用の変更は [app.patch](build/phase2-verification/step10-d/20261224-0645/app.patch)。初回Checkで直前のAllと入力一致 |
| Dの候補 | [JAR](build/phase2-verification/step10-d/20261224-0645/candidate-final/hanaawase-1.0.0.jar) のSHA-256は `c8f62a5dd9c52302585186b1396763045038fe34d2be6b5bcb14a78414d49449`。target、配布試験の記録、退避先で一致 |
| 検証入力 | [source.sha256](build/phase2-verification/step10-d/20261224-0645/candidate-final/source.sha256) は275件、一覧のSHA-256は `1964efe48d54eb83a3785f3855a52bd3b42cd8c36d5e1a0cca19233cbeb38fc2`。生成物を含む799項目を再照合。入力273件は追跡済み。除外2件は固定Chromiumと更新試験専用の旧JARで、個別ハッシュはBと一致 |
| C修正後 | [直前のJAR](build/phase2-verification/step10-d/20261224-0645/previous/hanaawase-1.0.0.jar) は `eee40f0fdff7b328d98b41efae4758f0641e2167bfa587f3f38d45c34beda08f`。展開内容の差は共通ヘッダー、起動、出典のHTMLのみ。Dのテスト変更は配布JAR外 |
| C実測時 | B最終版 `7a3a9ec79516f6cc3de1c77689928069f9b6e37ec6e3ff0c0a44c35a50f5411b`。Dとは検証入力22件、展開した配布物はHTML・CSS・JSの18件に差。Java、DB、得点計算、札画像に差なし。保存・遷移・再開・表示速度と復旧後の画面を再検証。手動の操作感・通信・再起動は別枠 |

## 2. 問題別の確認

| 項目 | 現象・原因と対応 |
|---|---|
| 連打 | 旧版で札入力等を連打すると同じ改訂のPOSTが重なり、後着が409になり得た。C修正版でフォーム検証後、押下値を確保した時点でボタン無効化・処理表示・待機アニメーションを開始し、追加送信を抑止。サーバーの拒否・再送判定は維持。配布試験は登録、入力、保存、進行、削除確認の送信件数、入力エラー後の訂正を検査 |
| 次回戦 | 旧版で既に入力を開いた状態から累計へ戻ると、二重作成を避けるため開始フォームが発行されず、無効ボタンが残った。C修正版は所有者のNEWが同一試合の最小未登録番号と一致すれば選択0枚でも続行する。担当者未確認なら3人確認、確認済みなら同じ入力に戻す。第4回戦に札を残す配布試験と3・6・9・12回戦のMVC試験が合格 |
| D-F01／再開 | 旧版の両PCのEdgeで複数試合があると再開画面へ進めない場合があり、試合別にボタンの状態が違ったとの報告。PC2ではサーバー再起動後の別セッション表示の記載もある。セッション・試合ごとの原因は未確定。利用者が再現を報告するまで個別調査・変更を保留。上記2件の修正成功で解消と判定しない |
| 正式名称 | 共通画面上部、各タブ、起動見出し、出典ページを更新。タブは画面名を先頭に置く。配布試験で起動・開始・出典のタイトルとヘッダーを検証。JAR名・設定キー・DBの場所は維持 |
| 手順書 | READMEの「30分の無操作」だけでは画面内の札選択で延長されるように読めた。`OperationSession` と `UpdateCoordinator` の取得時・正当な通常POST終了時、拒否・GET・照会との違いを明記。次回戦の表示も更新。Phase1ガイドのテスト範囲を `build.ps1` の起動対象に限定し、MavenのJUnitと区別。再検査ログはBで別名保存・既存名拒否に変更済み |

## 3. 最終回帰

12月24日07:34～09:03、プロジェクト直下で `powershell.exe -NoProfile -File .\scripts\verify.ps1 All`、終了後に同じ入口で `Check`。終了0・[入力一致](build/phase2-verification/step10-d/20261224-0645/Check.log)。JDK 21.0.13.1、Maven 3.9.11、Node 22.22.0、既存のオフラインキャッシュを使用。

| 検査 | 実測 |
|---|---|
| Maven通常・配布 | 通常1,463、配布17。失敗・エラー・スキップ各0。B最終・C修正後と同数。62クラス、[XMLからのメソッド一覧](build/phase2-verification/step10-d/20261224-0645/candidate-final/methods.csv) 1,480件と両CI用レポート検査の件数が一致 |
| 配布JAR | Playwright 1.58.0・Chromium 145.0.7632.6の8件を含む。旧JARからの更新、別home、作業場所変更、CLI、ループバック、48画像10,248,086 bytesの同梱と個別ハッシュを確認。[試合履歴の表示例](build/phase2-verification/runs/20261224-073414-223-All/distribution-reports/s10-after-edit-768.png) |
| Phase1単独・Node | 得点等62、STEP4は7,778、STEP5は164、計8,004件。Nodeのデータ・スキーマ検証とも終了0、スキーマ12件。前回と同数。Allの `phase1.log`、`node.log` |

06:47開始の [旧副題でのAll](build/phase2-verification/runs/20261224-064703-907-All/) は副題訂正を受けて専用試験JVMを中断し終了1。結果を合算していない。専用プロセス・共通ロック解放と試験用DB等3,954件の排他読取りを確認後に再実行した。Dの証拠採取時にGit除外のツール2点まで追跡対象とした照合と、補助起動スクリプトの項目名とキー一覧の衝突を修正。アプリや合格基準の変更はない。

### 3.1 追加検証・復旧

[環境票](build/phase2-verification/step10-d/20261224-0645/20261224-091425-machine.log) は Windows 11 Pro 26H2 26300.10251、NTFS、Inspiron 14 5445、Ryzen 7 8840U、RAM 33,614,057,472 bytes、NVMe SSD空き635,648,286,720 bytes、1920×1080・59Hz。Bと機種は同じ。画面設定とブラウザ実版が異なる。Chrome 159.0.8154.113、Edge 159.0.4402.78。Bの比較値は当時の環境での値として扱った。

09:14～10:46にD直下の `follow.ps1` → `run-d.ps1` でBの補助試験を候補版に対し直列実行した。[時系列](build/phase2-verification/step10-d/20261224-0645/progress.txt)・[各終了値](build/phase2-verification/step10-d/20261224-0645/batch.log)・各フォルダー内の日時別ソースとログを参照。補助試験の終了値と性能の合否は別に判定した。初回の `mvc01` はjavacの型に関する注意がPowerShellの標準エラー処理で例外になり試験開始前に中断。標準エラーをログに残し子プロセスの終了値を検査するよう呼出側を修正し、`-StartAt Mvc -Suffix 02` で再開した。

| 試験と証拠 | 検証した内容 |
|---|---|
| [brand01](build/phase2-verification/step10-d/20261224-0645/brand01/) | 導入済みChrome・Edgeを専用プロファイルでヘッドレス実行。S00・01・02・07の名称と横幅768／1024／1280、出典のタイトル。登録3件・確定保存・第2回戦開始は各1 POST、処理表示とアニメーション、0枚と1枚の続行、同じ入力先、DBのQ配分・役を確認。ページの外部HTTP 0 |
| flow01／keys01 | 応答切断と同一操作の照会、代打・復帰、修正、欠番補充、再起動後に旧POSTを拒否。キーボード操作、画像欠落・破損時の停止。異常資源は専用の改変コピーを使用 |
| [recovery01](build/phase2-verification/step10-d/20261224-0645/recovery01/) | G6の第3回戦保存後に停止・取得。ガイドのSQLと同梱SQLの一致、取得時ログの上書き拒否、新規ログへの再検査を確認。第4回戦確定の原本を保全。元DB不在で作成・再読込を拒否。取得物を別パスに復元し、専用コマンドで登録後、復旧引数なしでREADY。履歴・成績・CLIを照合し、第4回戦・親A・札0枚で再開 |
| fault01／extra02／boundary02 | 試験用の障害注入で結果不明、反映失敗、異常終了、処理中の操作拒否と保存結果を確認。復旧の重複、旧登録、起動準備中のPOST拒否を検査 |
| mvc02／trace02 | 26組のMVC試験と観測用コピーの3組。30分境界・GET・不正CSRF・担当者・入力保持・S13の集計、準備・承認・改訂の順序。観測処理を配布JARへ混入させていない |
| locks02 | 専用子JVM終了後の再取得、ロック競合・権限拒否での非更新と専用ファイルのACL復元を確認 |

復元先と取得物のSHA-256は `f0872ed48520776205ea3549a4b7fe87b7f6bc764d74f5e579e6ef2b9ac52be9`。4回戦の保全原本は `20944541445c9bf07a738f16d3e746ee938f0f59e3dbcc99858b3089bd53b5b3`。照合先は [verified.csv](build/phase2-verification/step10-d/20261224-0645/recovery01/20261224-092043-370/verified.csv)。

### 3.2 性能とD-F02

初回 [perf02](build/phase2-verification/step10-d/20261224-0645/perf02/review/measures.csv) は09:44～10:46。小規模は1試合12回戦、PERFは100試合1,200回戦。各試行で独立したDB、プロセス、ブラウザプロファイルを使用。1280×800 CSS px、DPR 1、プロキシ等で外部通信を制限。表示は操作から読込と描画機会まで、札は入力イベントから、画像は空キャッシュで48枚読込まで。S13では固定名、全3,600役行・リンク・得点を確認。20回ごとに昇順19番目をp95とし、表は **p95／最大（ms）**。初回の全80試行と追加20試行の元データ・DB整合性・JAR・外部HTTP 0を照合した。

| ブラウザ・回戦数 | 札反映 | A→B | 計算保存 | 初回画像 | S13初回 | S13再表示 |
|---|---:|---:|---:|---:|---:|---:|
| 目標p95 | 100 | 2,000 | 2,000 | 5,000 | 2,000 | 2,000 |
| Chrome 12 | 30.2／30.5 | 1,500.0／1,594.7 | 1,432.6／1,465.1 | 2,425.1／2,446.4 | 707.3／730.1 | 630.7／681.2 |
| Edge 12 | 29.8／30.1 | 1,689.3／2,114.7 | 1,530.8／1,921.1 | 2,880.3／3,650.6 | 771.3／997.3 | 765.2／896.4 |
| Chrome 1,200 | 29.8／30.1 | 1,598.4／1,665.2 | 1,515.3／1,982.7 | 2,452.6／2,466.4 | 1,701.4／1,720.9 | 1,404.3／1,467.5 |
| Edge 1,200 初回 | 29.1／29.6 | **2,150.6**／2,172.7 | **2,001.1**／2,057.9 | 3,636.6／3,643.9 | **2,570.1**／2,675.6 | **2,151.3**／2,275.8 |
| Edge 1,200 再測定 | 29.6／29.7 | 1,712.4／2,103.1 | 1,966.1／2,278.0 | 2,539.0／3,632.1 | 1,880.4／2,787.2 | 1,462.5／2,296.1 |

- [初回の全値](build/phase2-verification/step10-d/20261224-0645/perf02/trials.csv)。Edge小規模は第14試行の遷移が最大。ナビゲーション開始から応答開始まで1,939.4ms、本文受信19ms。p95は合格。大規模の超過は遷移6回、保存2回、S13初回12回、再表示10回。別計測の初回準備・復元登録・再起動の最大は2,441.820／6,144.277／16,011.727ms。DB競合は設定5,000msに対し最大5,709.244ms。実時間5秒以内の保証はできない。
- 大規模Edgeの第1～3／4～15／16～20試行で、S13初回の中央値は1,643.4／2,435.5／1,668.6ms。応答開始までのサーバー待ちの中央値も895.5／1,427.8／889.0msと変動。HTMLは全て1,314,310 bytes。JAR再起動の中央値は11,156.5／15,520.5／11,106.3ms。複数処理が同じ時間帯に遅くなり、表示量だけでは説明できない。
- 10:47～11:03、`run-repeat.ps1 DRepeat perf03` で同一JAR・同一基準DBのEdge大規模だけを20回再測定した。[全値](build/phase2-verification/step10-d/20261224-0645/perf03/trials.csv)・[再試験IDと初回対応](build/phase2-verification/step10-d/20261224-0645/review/perf-retests.csv)。再測定のp95は全項目合格。第20試行では4操作が同時に遅く、S13初回は応答開始まで1,740.9ms、本文738.3ms、受信後292.5ms。対象データ、期限、合格基準、PC設定に変更なし。
- 最大値単独は調査対象。**初回のp95不合格4項目は原因や対策を特定できず、同じ設定で実測に差が出たため未解決**。開発者は次回、遅い時間帯のCPU・I/O負荷とサーバーの処理区間を対応付け、通常負荷での再現性、対策後の同条件各20回を記録する。検算・安全検査の省略、依存変更は行っていない。

## 4. 条件別判定と証拠の対応

[条件別判定](phase2-step10-conditions.csv) と [設計ケース](phase2-step10-cases.csv) を更新。[B・Cの計画と実施履歴](phase2-step10-runs.csv) は原本を保持し、サブ実行IDから [D明細](build/phase2-verification/step10-d/20261224-0645/review/runs-D.csv) を参照する。[残件のみ](build/phase2-verification/step10-d/20261224-0645/review/pending.csv) は旧版の未解決報告1件を含む。検証担当はCodex。実機の環境・原票の記入は利用者が担当する。

| 集計単位 | 合格 | 不合格 | 未実施 | 実施不能 | 合計 |
|---|---:|---:|---:|---:|---:|
| P2-T | 24 | 2 | 48 | 2 | 76 |
| P2-C | 143 | 1 | 60 | 3 | 207 |
| 有効なサブ実行枠 | 2,034 | 4 | 579 | 59 | 2,676 |

1. [照合記録](build/phase2-verification/step10-d/20261224-0645/audit.json) とDの `audit.py`、`decide.py` を参照。要件・画面・設計の範囲を展開し、試験の索引と見出し、207ケースの原文、親子関係、担当、連番を突合。重複・欠番・合格根拠の必須欄欠落は0。対象外欄、未実施の実測欄、実施できないCIのURL等は空欄を維持。
2. Aの2,668枠にBのS13の8枠と再測定40行が加わった。明細2,716行から、Bで再試験IDのある旧40行を履歴として分離。Bの旧不合格2件は当時の再測定先と対応。Dでは全試験メソッド一覧を再取得し、明細に挙がる273種のメソッド、CI対象クラス、補助試験の観測結果を照合した。Dの性能再測定10指標も追加の合格枠として数えない。
3. 例として同じQ保存のデータでT18等の送信・検算、T25の進行、T32の処理表示、T38の外部通信を別々に確認した。D明細の「根拠」はAllのメソッド名またはD直下の実行名。前提・入力・障害点は共通表の元IDを参照。Bと同名の試行もDのパス・実行日時・ハッシュで区別する。
4. 未解決の失敗、実施不能、未実施の順に優先し、全枠がそろった条件だけを合格とした。D-F01は旧版で条件に関係する未解決の不合格報告。特定のG6欠番ケースを実施したとは確認できないため、P2-T27の条件単位で管理する。D-F02はP2-C32-03の実測結果。よって条件とケースの不合格数は異なる。

### 実機・実戦の扱い

[受領原本](build/phase2-verification/step10-c/results/record-20261223060649506.json) のJARはB最終版。SHA-256は `8980cabc8964e95fa793d9335e5facbed2f5c16194609e83bd4cb24228f6e684`。端末票4件のうち両PCのEdgeは不合格。実行票の合格記入はP2-C01-03-C002、P2-C02-03-C002、P2-C04-01-C002。最初は実行IDと票の対応に不一致があり、いずれも確認した操作と実測の対応が不足している。

PC1の手動採取2組（Chromeで3回戦、Edgeで6＋12回戦）は各9ファイルのハッシュを確認。全21回戦で担当者3人、札ID1～48が各1枚、札点計264、得点計0。準備用auto1・auto2は除外した。PC2の実測ファイルは手元になく、実機間分離を確認できない。手計算に問題がなかったことと再起動後の成功は利用者報告として保持する。旧版の実績や一部の集計値から、最終版の全回戦・全役・全画面の照合完了は推定しない。

## 5. 対応範囲と未完了事項

| ID | 確認できた範囲・限界 |
|---|---|
| P2-V01 | Windows 11／NTFSでの確認。Linuxでは[05-6の制限](phase2-step05-6-results.md)を引き継ぐ。非対応のOS／FSや新規DB公開方式に対応を拡張していない |
| P2-V02 | 両ロック、権限拒否、異常終了、DB競合を検証。native close・OS資源の実故障・実機の電源断や機器故障は未検証 |
| P2-V03 | 最終版は未コミット。対象コミットのWindows固有9枠とUbuntu 50枠には該当ジョブ・URL・件数・XML・artifactがない。以前のコミットやローカル検査で代替していない。利用者の明示承認後に開発者が両OSのActionsとUbuntuループバック限定実行を照合する |
| P2-V04 | §3.2のD-F02が残る。物理切断、実際の2台、200%手動表示、札の絵柄、実戦と独立計算の対応は最終版の証拠待ち |
| P2-V05 | 測定PCのwinver・CIMはWindows 11 Pro、レジストリ名はWindows 10 Pro。実機ごとにwinverを記録する |
| P2-M02・03 | 既知の旧画像リンク欠落は本文・ガイドを使用。SLF4J NOP、Mockito agent、Node SQLiteの警告を確認。実行終了値、XML、実測結果を照合し、警告だけで依存や試験を変更していない |

## 6. 変更・保全と引き継ぎ

- 変更は `src/main/resources/` の `templates/fragments/common.html`、`templates/startup.html`、`static/card-credits.html` と配布試験 `DistributionBrowserIT.java`。資料は `README.txt`、`phase1-guide.md`、`phase2-screen-design.md` の名称例、`phase2-test-cases.md` の測定版、条件表・ケース表、本報告、[総括](phase2-step10-results.md)、[最新状態](phase2-current-status.md)。管理ファイルの削除、ステージ変更、commit、pushなし。
- [Dの実機用キット](build/phase2-verification/step10-d/20261224-0645/packet/kit/guide.html) を旧キットと別に生成。[PC1 Check](build/phase2-verification/step10-d/20261224-0645/packet/results/PC1/check-20261224-110444-821/) で553件一致。[両ブラウザの確認](build/phase2-verification/step10-d/20261224-0645/kit-check01.log) で8票・579枠、3幅、48画像、固定・変更検出、ダウンロードと再読込に合格。OSの保存ダイアログは専用ファイルへの代替処理。PC2用ZIPは554ファイル、CRC確認済み、SHA-256は `ecf657dedcf55d4546bec3539810a3ef5a56d30be289c164bfa388e74516c9b6`。別PCへの転送・回線切断・OS再起動は実施していない。
- 検証にはD配下、既存のbuild内の試験専用home・DB・tmp・プロファイルのみを使用。実利用DB・home・既存バックアップ、Cのキット・記録原本への書込みなし。[終了確認](build/phase2-verification/step10-d/20261224-0645/release.log) で今回作成・更新された試験用DB・ロック等6,801件の排他読取り後に解放。専用プロセス・共通ロック・8081待受の残存なし。
- 全76条件の合格に至らず、**STEP10進行中・MVP完成判定保留**。残件のID・担当・再開手順は[総括](phase2-step10-results.md)を参照。

## 7. PC2の実機キット修正

2026年12月24日午後 JST。PC2の開始時点は `main c8d61e861297268ade8551d367a865bc19be6849`、ローカルの origin/main と一致、差分なし。§1～6は午前の検証記録。今回の対象はDの検証手段のみ。[調査](build/phase2-verification/step10-d/20261224-1430/investigation/) と [再生成版](build/phase2-verification/step10-d/20261224-1443/) を区別する。

### 原因と旧版への影響

- 旧Dの Check PC2 は13:56と14:01に field.ps1 105行目の `sqlite3.exe -version` で停止。CodeIntegrity/Operational に旧Dの絶対パス、PowerShell、イベント3077が計6件あり、Policy ID は `{0283ac0f-fff1-49ae-ada1-8a933130cad6}`。SmartAppControlState は On。2試行の run.log は開始行まで。[Microsoft の記録仕様](https://learn.microsoft.com/windows/apps/develop/smart-app-control/test-your-app-with-smart-app-control) と一致する。旧Dの553件は全一致。C・DのCLIは同一の `12fcfacba589ec810d824688074c7b5065e0f117378fc5a50a3816a9dc158b18`、NotSigned、ZoneId 3。署名・出所・評判のどれが判定を決めたかは未確定。オンライン再試行でも失敗したとの報告。
- CとDの field.ps1 は改行を除き保存基点とJARハッシュの2行だけ異なる。旧Checkは同梱物、Java、CLI、両ブラウザを確認。旧Collectは停止後のコピーで検査SQLを1回、JSON抽出を9回CLIで実行するため同じ影響を受ける。Startは新規専用homeと必要な人工DBを準備、Resumeは既存READYとDBの場所を検査して同じJARを起動。OpenはS00のREADYとDBをHTTPで検査し専用プロファイルで開く。3操作はCLIを起動しない。本体はJDBCで、旧Cの12月24日14:05のResumeにもJVM起動記録あり。12月22日のCのCheckは2回CLI 3.55.0で成功していた。現在のCのCLI実行可否は未確認。
- Cの[一覧と実測](build/phase2-verification/step10-d/20261224-1430/investigation/c-templates.csv)は551/553一致。book.htmlとstyle.cssの期待値は `08a1cd2`、現物は `e6744f6` で再現。guide.htmlは旧版。改訂混在により先頭のbook照合で停止し、CLIに到達しない。混在経路は不明。PC2のCの旧採取11組中10組はsnapshotと各9ファイルのハッシュ一致、1組は完了記録なし。Cは当時の履歴に限定。旧DのPC1実績と同一JARの既存回帰は対象範囲内で継承し、今回の失敗や別PC・別版・手動の未実施を補わない。
- PC2の既定の実行ポリシー Restricted は共通 verify.ps1 読込み前の拒否。今回は[起動したPowerShellだけ](https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.core/about/about_execution_policies?view=powershell-5.1) に RemoteSigned を指定。スクリプト実行後の3077は別の制御。Windows設定変更、除外、ブロック解除なし。

### 実装と検査

Git上にあるのはCの Python 生成器とひな型。Dの旧生成器は本checkoutにない。Cの prepare.py は旧CLIを照合・同梱し、人工DB生成時の検査はPythonのsqlite3モジュールを使用。PC2にないPC1のbuild専用スクリプトの履歴は確定できない。Cを保全し、[D生成元](phase2-step10-d/README.md)に prepare.ps1、field.ps1、FieldDatabase.java と test.ps1、FieldDatabaseTest.java を追加。旧Dの固定一覧と全ファイルを検査し、空の票・JDK・人工DB等を再利用。CLIを除き、候補JAR内のSQLite JDBC 3.50.3.0、Jackson Core 2.21.4と検証用クラスを加えた。新しい依存取得、アプリ・DDL・札・得点計算・JAR変更なし。

全操作でJAR固定値と一覧を検証し、一覧末尾でスクリプト自身も照合。CheckはメモリDBでSQLとnativeモードを確認。Collectは従来の排他・副ファイル確認とコピー前後のハッシュ照合を維持し、専用snapshotだけを `mode=ro&immutable=1` で開く。版1、integrity_check、8表、foreign_key_check、従来のORDER BYと9 JSON、logical.csv、run.logの完了行を維持。失敗時は完了扱いにしない。

初版 `20261224-1430` はtest3に展開して両ブラウザの正常系に成功した後、異常系で不採用。試験用コピーに作った `players.is_active=9` をSQLite 3.50.3の読取り専用接続では integrity_check が見逃した。[同一内容での比較](build/phase2-verification/step10-d/20261224-1430/integrity-probe/modes.log) で、immutable指定の有無によらずファイルはok、メモリではCHECK違反を検出。内部原因は未確定。本体は DatabaseSchema.checkData でも制約を確認する。再生成版はファイル検査に加え、同じバイト列をメモリに取り込みquery_onlyで再検査する。コピーの容量に応じたメモリを要する。[回帰](build/phase2-verification/step10-d/20261224-1443/regression-20261224-144339-562/) では当該違反・版違い・9表・FK違反をすべてJSON出力前に拒否、各DB不変。3回戦の正常コピーは9 JSONの全列・型・順序を照合。記録票・一覧・候補JARの改変時も停止した。

### 最終版 20261224-1443 の実測と引き継ぎ

PC2で14:42～14:53に検証。以下の相対パスは [今回の証拠](build/phase2-verification/step10-d/20261224-1443/) 内。転送した実績と混同しないよう、生成先・展開先ともPC2で記録した。

| 検査 | 結果・証拠 |
|---|---|
| 再生成 | 旧Dを `-SourceKit` に指定。3種の試験用コピー（1・3・1,200回戦）、JAR内と元画像48枚、8票579枠を照合。CLIを含まない [ZIP](build/phase2-verification/step10-d/20261224-1443/packet/step10-d-20261224-1443-windows.zip) は287,535,410 bytes、556ファイルの個別SHAとCRC合格。ZIP SHA-256 `4eaa706e7ecfd6e2055db3ec906e253a91905fd7f24bdf9471a14704b582be55`。files.csv は `8a4587e7998fbb93352bba13ad77f1b4b5ed6c98b78c93b218865c013f1d73dc` |
| Check PC2 | 生成先 `packet/results/PC2/check-20261224-144356-455`、ZIPを新規展開した `C:\project\hanaawase_test4` の同じ相対位置の `check-20261224-144429-209` で各555件一致。Java 21.0.13.1、SQLite 3.50.3、JDBC 3.50.3.0 native=true、Chrome 158.0.8127.108、Edge 159.0.4402.78 |
| 実ブラウザ | [自動試験の記録](build/phase2-verification/step10-d/20261224-1443/automation/) と展開先の `packet/results/PC2`。Edge `C39-01-auto2` は初回作成・試験人物1名の登録と再起動後の表示、Chrome `C42-01-auto2` はupdated.db専用コピーで確定1回戦・48札・5役。各々Start、Open、起動中Collect拒否、専用Ctrl+Cと正常停止、Collect、Resume、Open、再度の拒否・正常停止・Collectを確認。4回とも実JVMのsqlitejdbc.dllを確認しSHA-256は `8f234cc28e5e797c4b8fa23f329c77be89541f1635384f6e35dccca116d79454` |
| DB・証拠 | 4回の採取すべてで排他読取り成功、副ファイルなし、版1、8表、integrity=ok、fk=0。logical.csvの各9ハッシュと実ファイルが一致。再開前後の9 JSONとsnapshotも同一。DBのSHA-256はEdge `0ac45569d4413515de482b89056205def4e841b7392094087f1c20ea56292e26`、Chrome `ef66f0b21702b639c55b13cf7613943b42c839a1407fe5b5aec1ddb8f08e0f4c`。旧CのCLI出力と共通するDDL・札・空配列もバイト一致。旧Cで試合1件・担当4件の2ファイルは新規空データと内容が異なる |
| 拒否試験 | 生成先でDB・Lifecycleロック・DBロック・管理記録の使用中、wal・shm・journal残存、READY不一致、DB欠落、同名Startを拒否し、DBを新規作成・変更せず。初回 `refusals-145006` のjournalとmissingは名前長で引数拒否のため無効。試験補助を修正し、未到達のusedと合わせ `refusals-145140` で各拒否理由まで確認 |
| 手順書・記録票 | [UI記録](build/phase2-verification/step10-d/20261224-1443/ui/) のChrome 144805、Edge 145112。Playwright 1.58.0のオフライン設定、3幅、検索、48画像、3人分未記入・固定後変更・別JSON・既存名の拒否、ダウンロード・再読込みに合格。ページ外部HTTP・エラー0。初回Edgeは代替保存用の関数登録で待機し、専用試験JVMだけを終了。代替保存内容を取得して新規ファイルに書き戻す方式でEdge再試験。OSの保存ダイアログは未確認 |

[終了確認](build/phase2-verification/step10-d/20261224-1443/release.log) でSmart App ControlはOn、Defender有効、実行ポリシーRestricted。今回の関連3077追加なし。両試行のDB・ロック等106件を排他読取り後に解放。専用プロセス、共通ロック、8081待受の残存なし。実利用home、DB、バックアップ、既存のtest・test2、原票・証拠への書込みなし。既存のCIキャッシュを利用。[共通Check](build/phase2-verification/step10-d/20261224-1443/common-check.log) はJDK・Phase1依存5件確認後、Node未検出で中断。PC2には固定Chromium・更新用旧JAR・午前のAllログもない。今回の変更は共通検証入力外、配布候補不変のためMaven・Phase1・Nodeの全回帰は再実行していない。午前の合格と区別する。

変更は `phase2-step10-d/` の6件、本報告・総括・最新状態の計9件。削除・ステージ・commit・pushなし。GitにZIPや生成物を含めない。利用者による反映後、PC1では[手順](phase2-step10-d/README.md)に従い既存の旧Dから再生成可能。同じZIPの端末差を試す場合はPC2の1443版ZIPそのものを転送して上記SHAを再照合する。PC2の手動試験はtest4を使用。実際の別PC転送、回線切断、OS再起動、目視と実戦は未実施。**今回のキット障害はPC2で解消。STEP10進行中・MVP完成判定保留**。§4の76条件の内訳と§5の保留を維持する。
