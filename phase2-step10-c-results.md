# Phase2 STEP10-C　実機・実物札・実戦テスト

**2026-12-18 JST　10-C準備完了・実測待ち。** 実機の合否は未判定。次は [手順書 第1節](build/phase2-verification/step10-c/kit/guide.html#ready) で端末を記録する。実測を受け取るまで共通表のC判定は変更しない。

## 1. 目的・範囲

[工程指示](phase2-step10-c-codex.md)、採用ルール、[要件§8・8.1](phase2-requirements.md)、[画面§2～9](phase2-screen-design.md)、[設計§4.3・12～14](phase2-design.md)、[試験§1～5・7](phase2-test-cases.md)、[A](phase2-step10-a-results.md)・[B](phase2-step10-b-results.md)の担当分を照合。今回は利用者がオフラインで実測できる準備と、操作手順・記入票の自動確認を行った。D・Phase3は未着手。

- 開始時は `main` の `3bdfbae74b2b4be41a71e0e734ac9e0049b65ca8`、追跡・未追跡・ステージ差分なし。前回報告の `af2b3ed`＋作業差分はすでに取り込み済み。今回の変更は検証入力の外にある。
- [Bの修正後候補](build/phase2-verification/step10-b/20261217-0327/candidate-final/) と `target`、直近Allの配布記録、キットのJARが一致。SHA-256 は `7a3a9ec79516f6cc3de1c77689928069f9b6e37ec6e3ff0c0a44c35a50f5411b`。入力一覧は `24faced60c5956cdf7c27a3131c3f37afb283f124c5527705d35beb87c466e24`。実機確認を妨げる既知の重大な不整合は今回の照合範囲で検出しなかった。

## 2. 準備したもの

- [手順書](build/phase2-verification/step10-c/kit/guide.html)に、端末・版・通信条件の確認、起動・照会・停止・再開、試験の順序、画面とDBの照合先、異常時の保全を記載。既存の [専用home手順 D-8](phase2-step05-4-results.md) と [利用案内](README.txt) を使用。各PCのプロジェクト直下で Windows PowerShell の別プロセスから実行する。
- [記録票](build/phase2-verification/step10-c/kit/book.html) は端末、C全枠、札、同等候補、手計算、照合、S13測定、差異の8種。[CSV](build/phase2-verification/step10-c/kit/forms/) と印刷も利用可能。手計算は入力前に3人×1回戦ごとに固定して別名保存。各月枚数、16役の不成立・加算・成立除外、枠と個人、照合後の実測欄を区別した。SHA-256は再読込時の内容照合に使用し、算術の正しさや作成日時の証明は行わない。元の紙・記録も保全する。
- `field.ps1` の Check は同梱物の照合、Start は未使用領域の起動、Open はS00のREADYとパスを確認して新しいプロファイルを開く。Resume は登録済みの同じ専用DBで起動。Collect は停止後の排他読取りと副ファイル確認を経て、コピーを読取り専用で検査し、DDL・8表・ハッシュを保存する。PC・ブラウザ・試験別の実行先は [results](build/phase2-verification/step10-c/results/)。`-auto` に数字を付けた領域と今回のCheckは準備確認に限定。
- [PC2展開用ZIP](build/phase2-verification/step10-c/step10-c-windows.zip) は候補版、既存JDK 21・SQLite CLI、素材と空票、B由来の人工DBコピー3個を同梱。試験結果・ブラウザプロファイル・実利用データは含めない。転送はしていない。

## 3. 変更ファイル

- 新規 [phase2-step10-c/](phase2-step10-c/) に `prepare.py`（Python標準ライブラリで生成）、`field.ps1`、`guide.html`、`book.html`（ひな型）、`style.css`。利用時は生成済みのkitを開く。本報告を新規作成し、[最新状態](phase2-current-status.md)を更新。追跡ファイルの削除なし。
- Git対象外の [step10-c/](build/phase2-verification/step10-c/) に kit・ZIP・試験用home・tmp・プロファイル・結果と証拠を配置。アプリ、得点計算、マスタ、DB仕様、依存定義、テスト、共通スクリプト、共通CSV3表に変更なし。

## 4. 受け入れ条件・ケース対応

[共通明細](phase2-step10-runs.csv)のCは61ケース579枠。Chrome・Edgeの手動各238、実物65（画像48・候補13・訂正等4）、実戦21、独立手計算9、2台分離8。サブ実行ID・入力・前提・期待結果は共通表と正本の参照行を照合した。実戦の票は3回戦以上の1試合と別の12回戦分を各最大12回まで用意。必要な追加回戦・再試験は初回を維持して明細を増やす。

| 対象 | 現地の確認と必要な証拠 |
|---|---|
| C31・32、BのP2-V04・05 | winver、両実ブラウザ、19画面×5条件・各状態、操作性・実ズーム・DOM寸法。両PCのS13の長い固定名・リンク・初回と再表示の値 |
| C24・72 | 48枚の実物と同梱画像、候補13組の5条件、ID差・非同等・枚数差・読込失敗。画像だけの同等認定は0組を維持 |
| C33～36、C17・28・29 | 実戦記録、固定前後の別票、代表1人の通し操作と履歴・中断・修正・代打・復帰、担当別の画面・DB照合 |
| C37～42・47 | 実2台×4時点、切断・空キャッシュ・OS再起動、同一homeでの再開、更新・復元後の実画面。Bの更新・登録証拠と対応付ける |
| その他 | C担当欄で人物、開始、入力保護、修正・削除、照会、期限、異常案内、A変更時のB維持等を実測。障害注入等はBの担当範囲と分ける |

## 5. 今回の検証と証拠

2026-12-18 12:26～13:35 JST。以下の相対パスは [準備確認 20261218-1226](build/phase2-verification/step10-c/20261218-1226/) 内。前回の [All](build/phase2-verification/runs/20261218-080617-207-All/) はBの結果。今回は再ビルド、All、Maven・Phase1単独・Nodeの全回帰、CIを実行していない。

| 実施 | 結果 |
|---|---|
| `git --no-optional-locks status -sb`、HEAD・全未追跡、前回のロック、`powershell.exe -NoProfile -File .\scripts\verify.ps1 Check` | 開始・終了とも直近All PASS、same inputs=True、終了0。Check自体の試験実行なし。`before.log`、`Check.log`、`Check-final.log` |
| `prepare.py` の runtime、forms、manifest、pack を段階実行 | `runtime2.log`、`forms.log`、`pack.log`。274入力を再ハッシュ。候補内48画像のID・パス・個別bytes・ハッシュがB一覧と元PNGに一致、計10,248,086 bytes。各人工DBはSHA・整合性・版・8表・行数・外部キーを照合 |
| `field.ps1 Check PC1`、ZIPを同じPCの別領域へ展開後も実行 | `check-kit.log`、`extract-check.log`。両方で一覧553件一致。JDK 21.0.13.1、SQLite 3.55.0、Chrome 159.0.8154.59、Edge 159.0.4402.55。ZIPは一覧自身を含む554件、CRC検査成功、SHA-256 `2cd350bbf4386f0adb6d1734c516260ba5122db9ce76920300e6d76282f85a05` |
| `smoke.py`、配布試験の `windows-console.ps1` から Start・Resume・Collect | `smoke1.log`・`smoke2.log`。新規専用DBでS00のREADYと指定領域、S01、ループバック取得48画像、起動中の採取拒否、Ctrl+C後の採取・再起動を確認。Bの旧版更新後・復元後G6のコピーは次が2・4。長い履歴のコピーは1,200回戦・通算+168,000・平均140.0を確認。各コピーのDBハッシュ不変 |
| `flow.py`、`resume.py`、`browser-entry.ps1`、`flow.cjs` | `flow1.log`・`resume-browser.log`、`C39-01-auto2-Start/headless.log`・`C39-01-auto2-Resume-125140/headless.log`。Openの最終ブラウザ起動だけをヘッドレスChromeへ差し替え。専用G6・Q保存、未保存の第2で1枚選択、正常終了。アプリ再起動後にS10、S13の3人、担当ID 1・2・3を確認し第2・親B・選択0で再開。ページの外部要求0。採取で得点+140／−135／−5、札48、役5、確定1件。再開前後のDB SHA-256 `50eb3e96cad497b0b846dc8bafb7ee992b3fbf475c6876b3eefe0dd53ac8bc09` |
| 既存Node・Playwright 1.58.0 の `check-browser.cjs browser4` | `browser4.log`・`browser4/`。実行ファイルのChrome・Edgeをヘッドレスで直列起動。手順と記録票をローカルファイルで開き、3幅の横溢れ、ケース検索、48画像、3人分の未記入拒否・固定、変更検出、保存・再読込と別のファイルの拒否を確認。ページの外部要求・ブラウザエラー0。保存ダイアログを試験用に置換した経路と、実際のJSONダウンロード経路を分けて検査。利用者のWindowsダイアログ操作は未確認 |

## 6. データ保全・終了

開始・終了の `db/hanafuda_cards.db` は `a497877b00c58e4a78d6398a24825c990b503c68a7edd936dfcb618e95c797ae`、副ファイルなし。実利用homeの `.hanaawase` ディレクトリ更新日時は12/13 06:24:11 JSTのまま。実利用DB・home・バックアップへ書込みなし。home内全件のハッシュ比較は未実施。B原本・既存証拠は保持。ステージ変更・commit・push・ロックの強制削除なし。

`process-check.log` で専用ブラウザ残存0。`finish.log` で今回のサーバー終了ログ8/8、C領域のDB・ロック・管理記録等75件と前回一覧9,856件の排他読取り・解放に成功。使用中0、共通ロック・Java・8081待受なし。

## 7. 試行時の問題・未実施

準備時にBの配布要約がUTF-16だったため読込みを修正。PowerShell 5.1 の共通ロック生成で型が曖昧だったため列挙型を指定。記録票の試験用保存先としてブラウザの非公開領域を使用する試みはローカルファイルで拒否され、専用ファイルを使う試験と利用者が保存先を選べる別経路で再検査した。最初の再起動確認は試験側の条件によりブラウザ部分が初回だけだったため、同じDBで再開操作を別途確認。候補JARには変更なし。

本人による実ブラウザ操作・OS実版確認、Wi-Fi／有線切断、OS再起動、実2台、実物札の判別、実戦と独立手計算は現地の実測待ち。別領域への展開、通信制限を施したヘッドレス確認、アプリ再起動からはこれらを判定しない。Bの対象版CI固有59枠はDへの残件。

## 8. 再開位置

利用者は手順書第1節の環境確認・票の保存から開始。現地の都合に合わせて実施し、PC・ケース・記録票・入力前の原票と証拠の場所を伝える。次回はGit・Check・候補版・各票を照合し、実施した分を共通表に反映。差異は再現条件と影響を記録し、誤記録・消失の疑いがあれば当該試験を止め原本を保全する。既存の試験領域を作り直さない。

## 9. 判定

**10-C準備完了・実測待ち。Cの579枠は未実施。** Dの76条件、MVP完成・実戦投入の判定は保留。

## 2026-12-20 追記　途中記録から再開する手順

- PC1 の [途中記録](build/phase2-verification/step10-c/results/record-20261220003115787.json) は Chrome と Edge の環境票に12月19日の Check を記入済み。保存時に表示していた差異票 F01 は空欄だった。改訂後はその場合に最初の記入済み項目を表示し、他の票にも「記入済みの項目へ」から移動できる。次は [第1節](build/phase2-verification/step10-c/kit/guide.html#ready) の winver 追記と別名保存。PC1・Chrome の C39-01 は使用済みで、server.log に12月19日23:00:44 JSTの正常終了あり。通信条件、保存した回戦、OS再起動の判定は保留。
- `main 08a1cd2` に対し [ひな型](phase2-step10-c/) の guide.html、book.html、style.css と生成済み kit の同3点・files.csv を更新。起動と再開、正常終了、採取、判定、手計算と実測を分け、各票に調べ方と記入例を追加した。JAR、8種の票データ・項目順、固定方式、共通表、PC2用ZIPは維持。実利用DB・home・バックアップの操作、既存ファイルの削除なし。
- 10:35～10:36 JST、[改訂前ファイルと照合記録](build/phase2-verification/step10-c/manual-20261220/) の refresh-run2.log と [最終確認](build/phase2-verification/step10-c/manual-20261220/run2/) を参照。field.ps1 Check PC1 は553件一致。Chrome 159.0.8154.108 と Edge 159.0.4402.55 のヘッドレスで全816項目の表示、5幅、リンク、指定JSONの両票読込み、別ファイルの1欄追記・再読込みと全既存回答の一致を確認。既存の check-browser.cjs も両方成功。固定・変更検出、画像48枚、ダウンロードと内容照合を含む。ネイティブの保存先選択は代替処理で試験。原本のSHA-256は前後とも `10c125f18523ffa6cc00ff6268d46f88c27f430b04d1ddd0288ae7aaa9ae86e9`。
- 共通Checkは直近All PASS・入力一致。検証用ブラウザ、共通ロック、8081待受の残存なし。アプリの再起動、全回帰、実機での操作・実戦は今回未実施。共通表のC判定は未更新。**手順改訂完了、実測と照合は継続。**
