# Phase2 STEP05-6 配布JAR・オフライン・CI検証

## 1. 目的と範囲

設計14.3.6に従い、STEP05-5までの基盤をJARにまとめ、同梱資源・別作業ディレクトリでの起動・再起動・復旧とCIを検証する。対象は`main`のSTEP05-5コミット`bc9c0f13c26c02c5744f14fd6957223d68240e0e`とSTEP05-6作業差分。試合等のWeb業務機能はSTEP06～09、最終版の全体受け入れはSTEP10で扱う。

## 2. 実装と変更ファイル

| 領域 | 変更ファイルと内容 |
|---|---|
| 起動とパッケージ | `pom.xml`でSQL・札マスタ・48画像・テンプレート・CSS・出典を同梱。Playwrightは配布テスト用プロファイルのみに追加。`.gitattributes`、`mvnw`、`mvnw.cmd`、`.mvn/wrapper/maven-wrapper.properties`でMavenを固定 |
| S00 | `src/main/resources/templates/startup.html`と`fragments/common.html`へ接続不能時の案内と出典導線を追加。`src/main/resources/static/card-credits.html`に作者、ライセンス、48枚の出典を記載 |
| SQL・Node | `db/migrations/001_add_game_tables.sql`の冒頭コメントに新規準備専用と明記。`db/verify-schema.mjs`と`samples/verify-data.mjs`は専用DBの引数を受け付け、`scripts/verify-node.mjs`が隔離DBを作る |
| 配布・CI検証 | `src/test/distribution/`にJAR内容、別JVM、固定ブラウザ、Windows更新・復旧の検証を追加。`.github/workflows/ci.yml`、`scripts/verify-ci-reports.ps1`、`scripts/verify-loopback.sh`、`scripts/prepare-ci-java.ps1`で2 OSの実行、件数確認、ネットワーク分離、証拠保存を設定。既存の別JVMテストへ終了・出力の診断を追加 |
| 手順と報告 | `README.txt`、`ci-setup.md`、本文書、`phase2-current-status.md` |

## 3. 主な受け入れ条件との対応

| 条件・ケース群 | 検証する基盤範囲 |
|---|---|
| P2-C24-01～05・P2-C72-01～02 | JAR内の札IDとPNGの対応、元画像とSHA-256、復号、出典。実物札との照合と業務画面の入力阻止はSTEP07・09・10 |
| P2-C37-01～02・P2-C38-01～04・P2-C39-01 | 別home、JAR移動、空のブラウザプロファイル、外部ページ資源要求、S00の接続案内、正常終了・再起動。Windowsの物理通信遮断は別途実機確認 |
| P2-C40-01～P2-C47-09 | Windows初回・再起動・更新・保全と、破損・版違い・構造違い・明示先不在・利用済みDB不在の停止。専用コマンドの検証と通常起動への引継ぎ |
| P2-C48-03・P2-C55-01～P2-C58-03・P2-C69-03 | 別JVMでの競合、同一DBのCLI更新拒否と読取り、終了後再取得。旧フォーム・トークン・旧CSRFは既存Web統合回帰で検証 |

## 4. 修正経緯

- S00へ状態確認用JavaScriptを追加した時点で、読み取り専用S00のスクリプトを禁止する既存テスト2件が失敗した。状態確認リンクを通常のGETとし、E14を静的な案内に変更した。既存テストのソース・期待値は維持した。再実行では`WebReadinessIntegrationTest`の24件が成功した。
- 最初の配布検証ではWindows PowerShellの実行ポリシーと標準出力のCP932を考慮しておらず、別JVMのログ取得が失敗した。起動した検証用PowerShellプロセスの実行ポリシーと、子JVMの出力文字コードを明示した。改行入りの出典CSVはレコード単位に読み、復元時の検証票を利用ガイド所定の値で作るよう修正した。
- 既定の実行制限下で固定Chromiumの子プロセス起動が拒否された。承認された再実行では固定Chromiumが起動し、配布テストに合格した。中間の配布実行では破損DBケースの子プロセスがHTTP開始前に一度終了した。起動診断へ終了コードを追加し、最終実行では同じ破損DBケースを含む3件がすべて成功した。初回終了の直接原因は未確認。元の実行ログとテストレポートは保存した。
- JAR内のテスト混入検出を、名前の接尾辞からコンパイル済みテストクラスとの照合へ変更した。既存の実装クラス`RecoveryFiles$Verification`を誤検出していたためで、対象クラス照合に加えてテスト依存の混入も検査する。
- 以前のUbuntu CIはMaven検証で失敗していた。既存スイートにはWindows/NTFSの正式公開・管理記録保存を要求するものがある。既存テストと期待値を維持し、Windowsジョブで全スイート、Ubuntuジョブで対応する21スイートと配布時の安全停止を実行する設定にした。

## 5. 検証・証拠

証拠の保存先は`build/phase2-verification/step05-6/`。STEP05-5の別JAR、ツールハッシュ、既存データ領域の照合、修正前後のログとテストXMLを保持する。

### 2026-12-10のローカル最終検証（日本時間）

| 検証 | 結果と証拠 |
|---|---|
| Maven全回帰 | 12:39、`build/s56-verify/`の新規ローカルクローンにSTEP05-6差分を適用。Maven Wrapper `-o clean verify`で634件成功、失敗・エラー・スキップ0。`final-full-regression.log`、`full-regression-reports/`、`final-full-counts.log` |
| 配布JAR | 12:29、Failsafe 8件成功、失敗・エラー・スキップ0。別作業ディレクトリと別homeで、新規起動、既存DBの維持と最小未登録回戦への再開、専用復旧2種と復元先登録、競合・アクセス制限、Ctrl+C正常終了を確認。`final-distribution-verify.log`、`final-distribution/`、`final-distribution-counts.log` |
| 画像とJAR | SQL・札マスタ・48枚のPNG、画像と出典のSHA-256対応、テンプレート・CSS・実行時ライブラリを照合。配布検証対象は`target/hanaawase-1.0.0.jar`、SHA-256 `0e204e6f68b2481238e83ccdaf945c10621fbf41e9382e28fca774a38c06cccb`。`final-distribution/distribution-reports/`、`final-jars.sha256` |
| Phase1単独 | `build.ps1 -Verify`で計算7,840項目（固定62・契約7,778）とSQLite・CLI 164項目、計8,004項目成功。`final-phase1.log` |
| Node | Node 22.22.0でマスタ48枚・264点、正常4・異常12・役41、SQLiteスキーマの2スクリプトが成功。`resumed-node.log` |
| ブラウザ | Playwright Java 1.58.0とChromium 145.0.7632.6でS00・画像・CSS・出典、停止後の接続拒否、ループバック以外のページ要求0を確認。インストール済みChrome 158.0.8127.108とEdge 158.0.4370.61を空のヘッドレスプロファイルで起動し、READY・FAILEDの計4組で状態確認と同梱資源を確認。`installed-browsers-rzVMFV/`と`final-distribution/distribution-reports/` |
| 実行環境とCI設定 | Windows NT build 26300、NTFS、Temurin 21.0.12.1、Maven 3.9.11。actionlint 1.7.12、Bashの構文検査、SQL実行文のHEADとの一致を確認。`actionlint-final.log`、`tool-hashes.txt`。Windows製品名表記の差、Chrome／Edgeの設計固定候補との版差はP2-V05に残す |

## 6. 実利用データの保全

検証用のDB・home・ブラウザプロファイルは`build/`配下へ隔離した。既存`db/hanafuda_cards.db`のサイズ、SHA-256、更新時刻と、利用者home・バックアップディレクトリ・隣接DBファイルの有無を比較した。前後の状態は`protected-before.json`と`protected-after.json`を参照。

## 7. GitHub Actionsの途中経過

### 初回実行

承認済みの検証用ブランチ`codex/step05-6-ci`へ`16cdc740c879b9efb6260ea805a21ca0d9781c98`を送信した。初回はUbuntuの固定ブラウザ準備とWindowsの配布検証ステップが失敗した。Ubuntuは固定Playwrightに対応するUbuntu 24.04へ変更した。再実行ではブラウザ準備のログと失敗したJUnitケースを注釈へ出す。公開APIでは初回のジョブログとartifact本体の取得に認証が必要だった。[初回実行](https://github.com/inouejuk/hanaawase/actions/runs/48471942560) · [GitHubのUbuntuランナー更新](https://github.com/actions/runner-images/releases) · [PlaywrightのUbuntu 26.04対応](https://github.com/microsoft/playwright/issues/40117)

### Ubuntu 24.04での再実行

`d2f12131a539ba8848e80a4220524f48bb099b9b`で固定ブラウザの準備、Surefire 475件、配布テスト5件が成功した。外向き通信を遮断した再実行は失敗したため、インターフェース確認を現在のネットワーク名前空間に対する`ip link`へ変更し、失敗ログの末尾を注釈へ出す。[再実行](https://github.com/inouejuk/hanaawase/actions/runs/48475466106)

同じ実行のWindowsではPhase1 CLI、`ProcessLocksTest`、`WebLifecycleProcessTest`の別JVMケース計6件が失敗した。既存の期待値を維持し、Win32のJavaネイティブ文字コードと、テストで生成した別JVMの標準エラーを失敗時に記録するようにした。

`828f9f0c1f6dc8f57ab265288a2ce5dd54d5cb2a`のUbuntuでは、強制終了ケースのログ読取りと`Process.destroyForcibly()`によるパイプのクローズが競合した。`ProcessHandle`で子JVMに強制終了を送り、親の出力ストリームをEOFまで読み取るように修正した。ロック解放と再起動の期待値は維持した。[実行結果](https://github.com/inouejuk/hanaawase/actions/runs/48478879571)

同じ実行のWindowsで`native.encoding=Cp1252`を確認した。日本語のDBパスは`?`に置換され、日本語の名前を含むCLIは引数数エラーになった。CIのJDKコピーだけでJavaランチャーのプロセスコードページをUTF-8に設定し、同じ日本語引数と既存の期待値で検証する。WindowsのCP1252環境で標準`java.exe`へ直接渡す日本語の引数には制限がある。[Windowsのプロセスコードページ](https://learn.microsoft.com/en-us/windows/apps/design/globalizing/use-utf8-code-page)

`5e86458d45dfad9860a3499fe578668c2793a34a`のUbuntuでは回帰475件・配布5件・Phase1単独・Nodeが成功した。ネットワーク名前空間内でMavenの起動に失敗したため、接続ありのステップと同じJDK・Mavenキャッシュ・Chromiumの絶対パスを、利用者切替後のプロセスへ明示して再実行する。[実行結果](https://github.com/inouejuk/hanaawase/actions/runs/48482676085)

同じ実行のWindowsジョブは成功した。UTF-8ネイティブ文字コードと日本語引数の往復を確認し、全回帰634件、配布8件、Phase1単独、Nodeが通過した。artifactは`verification-Windows-1`（ID `16371409410`）。[Windowsジョブ](https://github.com/inouejuk/hanaawase/actions/runs/48482676085/job/148933865220)

## 8. GitHub Actionsの最終結果

検証用ブランチ`codex/step05-6-ci`、コミット`21c85e2573d8d2c3b6287e8e7c3ca7055d297b1c`のPush CIが、2026-12-10 15:23 JSTに成功した。両OSでPhase1単独とNodeも通過した。実行、ジョブ、公開注釈、artifactの応答は`build/phase2-verification/step05-6/github-21c85e2/`に保存した。artifact本体は認証付きのActions画面から参照する。[最終実行](https://github.com/inouejuk/hanaawase/actions/runs/48484979376)

| ジョブ | 実測件数と結果 | artifact |
|---|---|---|
| Windows | Surefire 634件、Failsafe 8件、失敗・エラー・スキップ0。CI専用UTF-8ランチャーで日本語引数と別JVM、既存データの更新・終了・再起動を確認 | `verification-Windows-1`（ID `16372643068`） |
| Ubuntu 24.04 | Surefire 475件、Failsafe 5件、ループバック専用でFailsafe 5件を再実行して合格。IPv4・IPv6の外向き経路がない状態を観測。失敗・エラー・スキップ0 | `verification-Linux-1`（ID `16373015789`） |

## 9. 残検証と工程判定

配布JAR、ローカル回帰、GitHub-hosted両OS、Ubuntuのループバック内動作の確認を完了した。Windows実機でWi-Fi／有線を切った初回起動・再起動は未実施で、STEP05-6の工程完了判定を保留する。異なる実機での代表操作、2台PCの分離、実物札、実戦、性能は対象の後続工程でも確認する。

## 10. Windows実機のオフライン検証と完了判定

2026-12-10 15:45:46～15:47:01 JSTに、有線LANが切断されたWindows／NTFS実機で利用者がWi-Fiをオフにし、配布JARの起動から終了まで検証した。開始前と終了後はIPv4・IPv6のデフォルト経路がともに0件だった。実行中は約1秒ごとの72観測すべてで、稼働しているネットワークアダプターはループバックのみだった。終了後、利用者がWi-Fiを戻し、接続の復帰を確認した。

| 確認項目 | 結果 |
|---|---|
| 配布JARからの初回起動・終了 | 前回の配布検証と同じSHA-256のJARを別作業ディレクトリから起動。専用homeでDBと管理記録を初期化し、S00がREADYに到達。初回と再起動後の2回とも正常終了 |
| オフラインでの表示 | Chrome 158.0.8127.108とEdge 158.0.4370.61の空のヘッドレスプロファイルで、初回・再起動後ともにS00、CSS、札画像のデコード、出典画面を確認。記録したページ要求32件はすべて`127.0.0.1` |
| 保存と再起動後の確認 | 初回の終了後、配布JARのPhase1 CLIで3人・3回戦の試合を作成し、第1回戦を専用DBへ保存。同じDBでWebを再起動してREADYに到達。回戦詳細と再開のJSONが前後で一致し、第2回戦・親Bからの再開を確認。再起動前後のDBのSHA-256も一致 |
| 実利用データ保全 | 既存`db/hanafuda_cards.db`と隣接ファイル、実利用home・バックアップを試験前後で照合した。試験の書込み先は専用の証拠ディレクトリ内 |

証拠は`build/phase2-verification/step05-6/windows-physical-offline/offline-d098e397/`の`results.json`、`network.jsonl`、Chrome・Edgeの画像4点、サーバーとCLIのログ、試験前後の保全記録。検証スクリプトは同じ証拠領域の`run.ps1`と`verify.mjs`。オンラインでの予行ではアプリ検証が通過した後にPowerShellの終了コード取得で判定が失敗したため、子プロセスのハンドルを先に取得するよう修正し、実際の切断試験で正常終了コードと`PASS`を確認した。今回の更新範囲は検証スクリプト・実機証拠・成果報告・最新状態。回帰・CIの件数は第5節・第8節の実行結果を引き継いだ。

**設計14.3.6のSTEP05-6を完了。** 配布JARの初回起動・保存済みデータの保持・通信切断下での再起動と、同じ基盤差分のWindows／Ubuntu CIの成功を確認した。STEP06へ基盤を引き継ぐ。OS本体の再起動、最終版の業務操作、別PC・2台PCの分離、実物札と実戦・性能は後続工程で確認する。
