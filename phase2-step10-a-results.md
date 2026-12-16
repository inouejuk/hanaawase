# Phase2 STEP10-A　検証対象と受け入れ実施表

**2026-12-17 JST、STEP10-A完了。STEP10-Bのローカル検証は開始可能。** 09-Fの検証入力と現行の実装・試験が一致し、CIに必要なソースの欠落は見つからなかった。STEP10の判定は全76条件・207ケースとも未実施。B以降の実行は次の依頼を待つ。

## 1. 目的・対象版

[09総括§3・6～8](phase2-step09-results.md)、[09-F§3～9](phase2-step09-f-results.md)、09-A～Eの結果、[README](README.txt)・[検証手順](ci-setup.md)を照合した。基準は採用ルール、[要件§8](phase2-requirements.md)、[画面§7～9](phase2-screen-design.md)、[設計§13～14](phase2-design.md)、[テストケース§1～7](phase2-test-cases.md)。親は番号基準の枠A→B→C、試合は枠別、個人は実担当者別。全16役と4例外、Phase1計算、SQLite user_version=1・既存8表、受け入れ基準を維持する。

- 照合ID `20261217-0118`。HEAD `main d38eb1ab2957e0cbe3800818bba771b485a2eda4`。ローカルの `origin/main` も同値。fetch・リモート実行状況の確認はしていない。開始時にステージ済み・未ステージの追跡差分・作業ツリーの追跡ファイル削除は各0。既存未追跡は `phase2-step10-{a,b,c,d}-codex.md` 4本のみ。保持した。
- 09-F報告時は `5a8c68e`＋作業差分。そこから現HEADまでのコミット差は30ファイル（追加6・変更23・削除1）。追加は `PlayerHistory.java`、`player-stats.html`、`PlayerHistoryTest.java`、`PersonalStatsMvcTest.java`、09-F・09総括の報告書。README・Phase1ガイド・最新状態の変更も追跡済み。仮画面 `upcoming.html` は意図した削除で、src・scripts・CI・READMEの旧参照は0。報告書の言及は履歴として残る。
- [09-DのActions失敗の記録](phase2-step09-results.md#6-未解決事項)とGitを照合。`f71e125` には削除テスト3本が先に入り、サービス本体がなく内部型も未修飾だった。テスト実行対象を絞ってもコンパイル時の欠落は防げない。`5a8c68e` で `RoundDeleteService.java` とControllerが入り、テスト側を `UpdateCoordinator.AcceptedUpdate` に修正。HEADにも実装・試験双方がある。09-Dローカル成功を同コミットのCI成功と解釈しない。

## 2. 入力・配布物・CI

| 照合項目 | 観測結果 |
|---|---|
| [09-F All](build/phase2-verification/runs/20261216-230425-280-All/) | `source.sha256` 自体のSHA-256は `f273c971daeb2ecbaa098191156dd96230b7779db88c9c7f563158362ed90ba7`。全274件を再ハッシュして一致。Checkで増減もなし。実装・試験・設定・固定入力の272件はHEADの同一表記のパスに存在。src、scripts、.github、.mvn、img、samples、examples、db/migrations内にGit除外された未追跡入力なし。Wrapperの起動ファイル2本も追跡済み |
| ローカル限定2件 | `build/ci-browsers/` の固定headless shellと `build/phase2-verification/step06/previous/target/` の旧版JAR。CIは[ワークフロー](.github/workflows/ci.yml)でブラウザを導入し、Windowsで旧版 `bc9c0f13c26c02c5744f14fd6957223d68240e0e` を別途package。キャッシュ・過去ログ・表示補助のVerifyScreens.javaは別checkoutに付かない。補助コードを本番・CIの依存にしない |
| 配布物 | 現存の `target/hanaawase-1.0.0.jar` は `98ad53de41ceaffe6a334b61e2160dfaa3b554e343a5137a2044eee162a62927`。09-F報告・Failsafe要約と一致。ZIP目録でもPlayerHistory・RoundDeleteService・player-statsを確認、upcomingなし。Aで再生成せず。最終版はBで再ビルドして新しいハッシュを保存し、差があれば入力・環境・内容を比較する |
| Windows | 追跡済み通常58クラス＋配布4。09-F既存XMLでPlayerHistoryTest 1、PersonalStatsMvcTest 6、DeleteRoundPersistenceTest 15、RoundDeleteServiceTest 17、RoundDeleteMvcTest 5を確認。通常は全探索。配布のWindowsDistributionITを含む |
| Ubuntu 24.04 | [対象一覧](scripts/ubuntu-suites.txt)は重複なし37クラス、全て追跡済み。上の5本のうちPlayerHistoryTestと削除の永続化・サービスを含む。正式READYを使うMVC 2本はWindows担当。配布はResources・Process・Browserの3 IT。ループバック専用環境の再検証と未対応の公開・記録保存時の安全停止を区別する |
| [CI検査](scripts/verify-ci-reports.ps1) | workflowは通常に対象指定、配布に `-Distribution` を渡す。対象・件数・失敗・エラー・skip、Phase1橋渡し、S13・削除等の必須メソッドを確認。指定された20メソッドは09-FのWindows XMLに存在。Windowsのみの個別条件とUbuntu共通条件を区別。実行時はブラウザ版・JARハッシュの出力も照合する |

**参考のみ**。09-F Windows Allは通常1,416、配布15（固定Chromium 8）、Phase1単独8,004、Nodeデータ・スキーマ、両レポート検査が成功。[表示記録](build/phase2-verification/step09-f/display-20261217-002139/)は同じJARでChrome・Edge各14画面×5条件、合計140の代表状態。今回確認したのは履歴・成果物・入力の対応。MarkdownやREADMEは共通Checkのハッシュ範囲外で、報告当時の文書のバイト一致は主張しない。

## 3. 変更ファイルと使い方

ルートに以下のUTF-8 CSV 3本と本報告を新設し、[最新状態](phase2-current-status.md)を更新。アプリ・テスト・仕様書・手順書の変更やファイル削除なし。CSVは3表をIDでつなぎ、履歴と今回の判定を分離した。

| 実施表 | 記入単位 |
|---|---|
| [条件別判定](phase2-step10-conditions.csv) | 76行。要件・画面・システム設計の行番号、ケース範囲、09総括の参考記録と最終確認点、B/C担当枝番。Dで対象版・全枝番の証拠・不足・再試験・根拠を確認し条件別に判定 |
| [設計ケース](phase2-step10-cases.csv) | 207行。前提・手順は正本§4、期待値は指定行の最終列と対応する要件。関連試験は候補。クラスの存在だけでは枝番内の網羅が不明なため「要確認」とした。Bで実行メソッド・対象入力と対応付け、Cで実機固有の証拠を追加。Dで再確認 |
| [実行明細](phase2-step10-runs.csv) | 初期2,668枠（B 2,089・C 579）。入力・組合せ、障害位置、担当層、OS・ブラウザ別の計画。実行ID以降は空欄。ケースID＋工程＋連番を一意なサブ実行IDとした。判定は全て未実施 |

計画枠数は必要実行回数の固定値ではない。BとDが担当するケース146、B・C・Dが共同で担当するケース51、CとDが担当するケース10。Bは自動・復旧・性能・CI、Cは実機操作・実物・実戦を担当。Dは全ケースの版・証拠照合、修正後の影響範囲の再試験と最終判定を担当する。代表操作の割当は§1・7に基づく計画で、各層で同じ全組合せを反復する必要はない。

1. 実行前に該当ケースを絞り、担当層と代表選定理由を確認する。基本経路は親ケースの前提・手順を使う。実際の入力、fixture別の変異、操作・障害点、OS・ブラウザ、状態・画面寸法、回戦数などで分かれたら明細を複製して同じ枝番の次の連番を付ける。画面に存在しない状態などは根拠を残して適用範囲を整理し、未測定を合格にしない。
2. `build/phase2-verification/<実行ID>/<ケースID>/` に専用領域を取り、版・差分・JAR、環境票（OS/build・機種・CPU・RAM・SSD・画面・JDK・Maven・ブラウザ・画像manifest）、前提票（絶対パス・home・fixture生成とhash・Clock・所有・改訂・世代）を紐付ける。共通検証の既存出力は実行ID・XML・該当メソッド等で参照する。
3. 実操作・HTTPと遷移・ラッチ順・PID・ロック・画面・DB・draft・操作記録の実測、前後hash／論理差分、証拠、CI URLとartifactを残す。同一実行の多観点は関連明細と共通証拠で結び、重複加算しない。秘密、Cookie、操作トークン、不要な個人情報を収録しない。
4. 判定値は未実施／実施不能／合格／不合格。実施不能は原因・不足物を記録。不合格は再現条件・原因・影響・修正commitと再試験を紐付け、初回結果を保持する。再試験は新IDで追記し、旧行からも参照する。Dでは必要な証拠と版がそろったものだけを合格とする。

## 4. 正本と旧版の照合

- 要件§8のP2-T01～76、画面§9、設計§14.5の範囲展開、試験§4の索引・見出し、09総括§3が一致。試験§4のケース行と両索引の範囲展開はいずれも207件。親番号・枝番・順序の不一致、重複、欠番、現行間の追加は各0。後段のS53・S54系の追加回帰表57行は基盤の確認観点で、P2-Cの追加ではない。
- `git log -- phase2-test-cases.md` の12版を比較。初版 `f24fdef` は76条件・200件。`d97b95e` で画像の層別化（C24-03～05）、異常終了等の分離（C30-05）、手動取得（C42-04）、フォーム準備と純読取りの区別（C63-03、C69-03）が加わり207件。既存行も開始・性能・2台PC・復元等を改訂。以後の版で§4ケース行に差なし。初版の200件を使うと追加の7件と改訂観点を取りこぼす。
- 実施例としてC09のA/B×12月×偶数部分集合、C10の奇数部分集合と複数月、C70の全置換を展開。C70-01の156枠とC70-02の同枠48枠でNEW・EDIT計204通り。藤・桐の2/2不成立48枠は分割時の証拠を共有。C73～76は§5のM0～MALL、MREMOVE、実際の保留から作るMODD3を区別。C63・68等は§6の更新入口、純読取り・フォーム準備と共通障害位置を分けた。

### 再照合方法

プロジェクト直下のPowerShellで次を実行する。表のID集合と順序、参照、明細の対応を検査する。行番号は今回の正本に対応し、改訂時は章の境界と参照を再照合する。実行結果の受け入れ判定は含まない。

```powershell
$ErrorActionPreference = 'Stop'
function Assert-Step10Ids($label,$want,$got) {
    if (($want -join ',') -cne ($got -join ',')) { throw "$label mismatch" }
}
function Expand-Step10Map($lines) {
    foreach ($s in $lines) {
        if ($s -match '^\| P2-T(\d\d)(?:～(\d\d))? \|') {
            $a = [int]$Matches[1]
            $b = if ($Matches[2]) {[int]$Matches[2]} else {$a}
            $a..$b | ForEach-Object { 'P2-T{0:D2}' -f $_ }
        }
    }
}
$test = Get-Content -Encoding UTF8 phase2-test-cases.md
$source = @($test -match '^\| P2-C\d\d-\d\d \|')
$ids = @($source | ForEach-Object {($_ -split ' \| ')[0].Substring(2)})
$ts = @(1..76 | ForEach-Object {'P2-T{0:D2}' -f $_})
Assert-Step10Ids 'requirements' $ts (Expand-Step10Map (Get-Content -Encoding UTF8 phase2-requirements.md)[521..602])
Assert-Step10Ids 'screens' $ts (Expand-Step10Map (Get-Content -Encoding UTF8 phase2-screen-design.md)[758..845])
Assert-Step10Ids 'design' $ts (Expand-Step10Map (Get-Content -Encoding UTF8 phase2-design.md)[1492..1535])
Assert-Step10Ids 'headings' $ts ($test -match '^### 4\.\d+ P2-T' -replace '^.*(P2-T\d\d).*','$1')
foreach ($file in 'phase2-test-cases.md','phase2-step09-results.md') {
    $index = @(Get-Content -Encoding UTF8 $file | Where-Object {$_ -match '^\| P2-T\d\d '})
    Assert-Step10Ids $file $ts ($index -replace '^\| (P2-T\d\d).*','$1')
    $expanded = foreach ($s in $index) {
        if ($s -notmatch '\| (?:P2-)?C(\d\d)-01(?:～(\d\d))? \|' -or $Matches[1] -ne $s.Substring(6,2)) {throw $s}
        $nn = $Matches[1]
        $end = if ($Matches[2]) {[int]$Matches[2]} else {1}
        1..$end | ForEach-Object { 'P2-C{0}-{1:D2}' -f $nn,$_ }
    }
    Assert-Step10Ids $file $expanded $ids
}
$t = Import-Csv -Encoding UTF8 phase2-step10-conditions.csv
$c = Import-Csv -Encoding UTF8 phase2-step10-cases.csv
$r = Import-Csv -Encoding UTF8 phase2-step10-runs.csv
Assert-Step10Ids 'conditions' $ts $t.受け入れID
Assert-Step10Ids 'cases' $ids $c.ケースID
if ($ids.Count -ne 207 -or ($ids | Sort-Object -Unique).Count -ne 207) {throw 'case count'}
$groups = $r | Group-Object ケースID -AsHashTable -AsString
Assert-Step10Ids 'runs' $ids ($groups.Keys | Sort-Object)
if (($r.サブ実行ID | Sort-Object -Unique).Count -ne $r.Count) {throw 'duplicate run'}
foreach ($row in $c) {
    $id = $row.ケースID
    $sub = $groups[$id]
    $ref = [int]($row.期待値参照 -split '#L')[1]
    $tid = 'P2-T'+$id.Substring(4,2)
    if ($row.受け入れID -cne $tid -or !$test[$ref-1].StartsWith("| $id | $($row.'前提・入力') | $($row.手順) | ")) {throw $id}
    if ($sub | Where-Object { $_.受け入れID -cne $tid -or !$_.サブ実行ID.StartsWith("$id-$($_.工程)") }) {throw $id}
}
"T=$($t.Count) C=$($c.Count) runs=$($r.Count)"
```

## 5. 今回の検証と証拠

2026-12-17 01:18 JST開始。[専用証拠](build/phase2-verification/step10-a/20261217-0118/) に開始時の `before.log`、読取り照合用 `audit.ps1` と `audit.log` を保存した。通常権限で専用領域の新規作成・ログ保存が拒否されたため、承認された個別操作で保存。権限設定の変更なし。

- `git --no-optional-locks status -sb`、`git rev-parse HEAD origin/main`、`git diff --cached`、`git diff --name-status 5a8c68e HEAD`、`git ls-tree`、`git ls-files`、`git grep`、`git log`、`git show`、`Get-FileHash`、ZIP目録、過去XMLとCI定義の照合結果は§1～2。旧版差は `git diff f24fdef d97b95e -- phase2-test-cases.md` と `git diff d97b95e HEAD -- phase2-test-cases.md` のケース定義行で確認。
- 01:48台に `powershell.exe -NoProfile -File .\scripts\verify.ps1 Check` が終了コード0。JDK 21.0.13.1、固定依存5件、Maven 3.9.11オフライン、Node 22.22.0、Chromiumと旧JARを確認。`Latest All PASS, same inputs=True`（20261216-230425-280-All）、`Environment check passed. No tests executed.`。Checkは新しいAll実行IDを発行しない。
- §4の照合結果は `T=76 C=207 runs=2668`。さらにImport-Csvで各表の担当枝番、明細数、工程、判定、実測・証拠・再試験欄の初期状態を照合。初期表の矛盾なし。§4の参照先はこの版の行番号。再編集時はIDを優先する。

## 6. 保全・終了確認

実利用DB・home・バックアップ、ステージ、履歴を変更していない。実アプリや試験用DB接続を起動せず、ロックファイル削除・他プロセス停止なし。CIMによるプロセス情報参照は拒否されたため、[共通手順](ci-setup.md)のGet-Process、active.lock、旧実行の対象ファイルの排他オープンを併用した。12月13～15日の古いRUNNING表示4件はそのまま保持。開始前の09-F対象1,846件は読取り専用排他オープン後に全て閉じ、使用中0。終了時の再確認は下記のとおり。

- 02:00:32 JST、09-Fの `release-files.txt` 記載のbuild内1,846件を再確認。欠落0・使用中0、全ハンドル終了。active.lockなし、java／javaw／javac／chrome-headless-shellは0件。共通コマンド終了後の新しいAll実行なし。
- `db/hanafuda_cards.db` のSHA-256は開始前後とも `a497877b00c58e4a78d6398a24825c990b503c68a7edd936dfcb618e95c797ae`、隣接副ファイルなし。実利用homeの `.hanaawase` ディレクトリ更新日時は12月13日06:24:11のまま。home内部の全ファイルの同一性検査は行っていない。
- Git差分は本報告とCSV 3本の新規作成、最新状態の更新、元の未追跡依頼書4本。ステージ差分0。`git diff --check` は最新状態に改行変換の予告のみ。報告書のPowerShell照合手順を読み戻して再実行し、§5と同じ件数を確認。

## 7. 未実施・制限

- Aの範囲に従ってアプリ改修・再ビルド・全回帰・Phase1単独・Node試験・復旧・性能・ブラウザ・実機操作・CI起動は行っていない。現版のリモートCI成否、各枝番の実測、全入力の自動試験対応は未確定。
- [最新状態の管理表](phase2-current-status.md)にP2-V01～05、P2-M02～03の根拠と解決条件を整理。旧PNG `phase2-test-case_P2-C42、第6章修正内容.png` は `bdddb42` で削除され参照だけ残る。手順と期待値は試験§6.3～6.4・Phase1ガイドにあるためBの阻害なし。実障害や環境差を推定で補わない。

## 8. 後続の必要環境・不足資料

| 工程 | 準備・判定に必要なもの |
|---|---|
| B 自動・CI | 再開時にGit・Check・過去入力・ロックを照合し、専用領域で共通検証を直列実行。JDK 21、Maven 3.9.11、Node 22.22.0、Playwright 1.58.0とChromium 145.0.7632.6、旧JAR。対象版の両OSのActions URL・runner版・XML・件数・画面・artifactとUbuntuのループバック記録が必要。未取得分はローカル結果と区別。push前には別途許可を得る |
| B 復旧・排他 | 実機に隔離したF0・BAD・G6・REC、同一の専用user.homeをWebと復旧用JVMへ指定。試験§6.3～6.4と[ガイド](phase1-guide.md)でC42-04→02の順。第3回戦までで正常終了・接続と両ロック解放→手動取得・照合票→元だけ第4回戦追加→別未使用先へ3回戦分復元・検証→repair-registry→終了・引数なし通常起動→S00、S01/S09/S10/S13、担当者3人確認後の第4回戦再開。旧プロセスと両ロックの終了記録、各パスと取得時点のhash・論理値が必要 |
| B 性能 | C32-03。固定実機・1プロセス・外向き遮断・ループバック、48画像の個別bytes・合計・hash、小規模と100試合×12回戦（結果3,600・札57,600）の整合済みDB。各20値の昇順19番目で札反映100ms、通常遷移と計算保存各2秒、空キャッシュ初回画像5秒以内。最大超過は原因調査、DB競合・初回準備・復元・再起動は別計測。最終環境票と測定値は未取得 |
| C 実機 | Windows 11候補26300.9974をwinverで確認。試験§2のChrome 158.0.8127.91／Edge 158.0.4370.45と09-F実測159.0.8154.59／159.0.4402.55は別。対象版の両実ブラウザでS00～13・D01～05、DPR1の3幅と1920×1080・200%を含む表示、マウス・キー・エラー、実2台の独立、Wi-Fi・有線切断とOS再起動の証拠が必要 |
| C 実物・実戦 | 実物48枚と全画像、候補の同月・目視区別不能な絵柄・同種・同点・全16役同扱いを照合。画像単独の同等認定0組を維持。代表者1人・PC1台、実戦3回戦以上と別の12回戦記録、入力前に固定した全札ID・月別枚数・担当者・独立手計算票が必要。実物・実戦資料と実測は未確認 |
| D 判定 | B/Cの証拠と最終版の差、既知制限、不合格・実施不能・未実施、修正と再試験を突合。全枝番の必要証拠がそろってから76条件を個別判定する |

## 9. 完了判定

**STEP10-A完了。Bの開始を妨げるソース欠落なし。** Aの引継ぎに利用者側で必須の作業はない。次の再開点はBの対象版・実行環境の再照合。STEP10-B以降・Phase3には着手していない。
