# GitHub Actions CI 導入報告

日常の検証は [ローカルの共通検証](#ローカルの共通検証) から始める。最新の実行結果は [検証結果と証拠](#検証結果と証拠)、現行のCIは [ワークフロー](.github/workflows/ci.yml) を参照する。冒頭から「手動プッシュ後の確認」までは初回導入時の記録。

## 調査結果

| 項目 | 確認内容 |
|---|---|
| 構成 | src/main/javaに本体、src/test/javaに検証クラス。samplesに固定入力・期待値、dbにDDLと既存DB |
| Maven | ルートのpom.xml、Java 21、UTF-8、maven-compiler-plugin 3.14.1 |
| 依存ライブラリ | SQLite JDBC 3.50.3.0、Jackson Databind 2.21.4。build.ps1はdependencies.ps1の固定バージョン・SHA-256も照合 |
| テスト | ScoringVerification、ScoringContractVerification、PersistenceVerificationの3クラス。計7,932ケース |
| 実行方式 | JUnitは未導入。mainメソッドを持つ検証クラスをbuild.ps1 -Verifyで起動し、失敗時は非0終了 |
| 設定ファイル | application.properties、application.yml、.env等は見つからなかった。DBパスは実行引数で指定 |
| Docker | Dockerfile・Compose設定なし。アプリ・テストにDocker依存なし |
| DB | 組込みSQLite。結合テストがbuild/step5-*/verification.dbを毎回新規作成。DBサーバー・接続パスワード不要 |
| 既存CI | .github/workflows/ci.yamlが存在したが0バイトの空ファイルで、実行可能な定義はなかった |

## 変更したファイル

- 空のci.yamlを[.github/workflows/ci.yml](.github/workflows/ci.yml)へ置き換え、CIを1本に統一した。
- 本書を追加した。

既存のアプリ本体・テスト・pom.xml・ビルドスクリプトは変更していない。機能・画面仕様の変更もない。

## CIの実行内容

1. push・pull_request・workflow_dispatchで起動する。
2. ubuntu-latestへソースをチェックアウトする。
3. Temurin Java 21を用意し、setup-javaのMavenキャッシュを利用する。キャッシュのキーにはpom.xmlを使用する。
4. ランナーへチェックアウトされたdb/hanafuda_cards.dbのコピーを削除する。既存の実DBをテスト入力として使用させないための措置で、ローカルや本番環境のDBには作用しない。
5. `mvn --batch-mode --no-transfer-progress verify`でMavenのビルド・検証・パッケージ作成を行う。
6. `build.ps1 -Verify`で、既存のJava検証クラス3つをすべて実行する。

現在の検証クラスはJUnitテストとして自動検出されないため、Maven verifyだけでテストが済んだとは扱わない。
最後のステップを必須とし、テストのスキップ指定やcontinue-on-errorは設定していない。

UbuntuのPowerShellではUSERPROFILEをHOMEへ対応させることで、既存のdependencies.ps1を変更せず、Mavenと同じ`~/.m2/repository`を使う。
SQLiteテストはSQLから新しいDBを初期化し、修正・削除・再開・障害時ロールバック・同時登録まで検証する。
実データのDB、本番サービス、APIキー、パスワード、リポジトリのSecretsは不要。自動デプロイは含めていない。

## ローカルで確認した結果

Windows・JDK 21で以下を確認した。

- Mavenのverify：BUILD SUCCESS。専用のbuild/ci-m2へ依存関係を新規取得し、コンパイルとJAR作成まで成功。
- 上記Mavenで取得した依存関係を使ったbuild.ps1 -Verify：計算7,840件＋結合92件、計7,932件すべて成功。
- YAMLの構文解析・重複キー検査と、3トリガー、ubuntu-latest、Java 21、Mavenキャッシュ、既存テスト実行などの設定確認：成功。
- ワークフローはci.ymlのみ。重複するci.yamlは残していない。

GitHubへのコミット・プッシュは行っていないため、GitHub上の実行結果とubuntu-latestでの実行は未確認。
ローカルでの検証結果と、GitHubでのCI実行成功は区別する。

## 手動プッシュ後の確認

1. ci.yamlの削除、ci.ymlと本書の追加を含め、利用者がコミット・プッシュする。
2. GitHubのActionsタブで「Build and test」を開き、Mavenと全検証テストの両ステップを確認する。
3. Pull Requestでも同じチェックが起動することを確認する。
4. 手動実行は、ワークフローがデフォルトブランチへ反映された後、Actionsの「Run workflow」から行う。[GitHub公式のworkflow_dispatchの条件](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch)

Mavenキャッシュの構成は[setup-java公式](https://github.com/actions/setup-java)を参照。
PowerShellを利用できるUbuntuイメージの情報は[GitHub公式ランナー構成](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md)を参照。

## Phase2 STEP05-6の更新

上記はCI導入時点の履歴。現行の定義は[.github/workflows/ci.yml](.github/workflows/ci.yml)を参照する。

- `push`、`pull_request`、`workflow_dispatch`でUbuntu 24.04とWindowsのジョブを起動する。Java 21とMavenキャッシュを使い、Maven Wrapperで3.9.11、Nodeは22.22.0を使用する。
- `-Pdistribution`に限りPlaywright Java 1.58.0をテスト依存に加える。Chromium 145.0.7632.6のheadless shellを先に導入し、テスト中はブラウザの自動ダウンロードを止める。
- Surefireの対象・件数・失敗・スキップと、Failsafeの配布テスト・Chromium実版を確認する。Windowsで全回帰を実行し、UbuntuではWindowsの原子的DB公開・利用管理記録保存に依存しない既存スイートを実行する。両OSで`build.ps1 -Verify`と`scripts/verify-node.mjs`も実行する。検証は専用DBを使う。
- Windowsは別に作成したSTEP05-5のJARでデータを作り、配布JARでの更新・再起動・復旧を確認する。Ubuntuはループバックのみのネットワーク名前空間でも配布テストを実行し、利用準備が整わない場合の停止を確認する。
- WindowsランナーのCP1252では、日本語のパスやCLI引数をJDKが変換する。`scripts/prepare-ci-java.ps1`でCI専用JDKコピーの`java.exe`にUTF-8のプロセスコードページを設定し、日本語引数の往復を確認してから既存テストを実行する。ローカル検証ではシステムの日本語コードページを使用した。[Windowsのプロセスコードページ](https://learn.microsoft.com/en-us/windows/apps/design/globalizing/use-utf8-code-page)
- テストXML、子JVMログ、JARとブラウザのハッシュ、実ブラウザの画面、失敗時のtrace、Ubuntuのループバック検証ログをActionsのartifactに残す。ブラウザ取得やテストの失敗はActionsの注釈にも表示する。

## ローカルの共通検証

プロジェクト直下で実行する。Windows PowerShell 5.1では次の形式を使う。UbuntuのPowerShell 7では先頭を `pwsh -NoProfile -File ./scripts/verify.ps1` とする。

```powershell
powershell.exe -NoProfile -File .\scripts\verify.ps1 Check
powershell.exe -NoProfile -File .\scripts\verify.ps1 Focus -Tests CardSelectionTest,PlayerSummariesTest
powershell.exe -NoProfile -File .\scripts\verify.ps1 All
```

| 引数 | 実行範囲 |
|---|---|
| `Check`（既定） | 実行中の共通検証との排他、生成先への一時書込み、JDK・Maven・Nodeの版、Phase1依存5件のSHA-256、固定ブラウザとWindows用旧JARの存在、直近Allの状態と入力ファイルの一致を調べる。Mavenの全依存解決とブラウザ起動は実行時に確認する |
| `Focus -Tests 名前Test,別名Test` | 指定した実在する通常テストクラスをMavenの `test` で実行する。カンマの前後に空白を入れない |
| `Maven` | 通常の `clean verify` とSurefireレポート検査。Windowsは全スイート、UbuntuはCIと共通の [対象一覧](scripts/ubuntu-suites.txt) を使う |
| `Phase1`、`Node` | それぞれ `build.ps1 -Verify -Offline`、`scripts/verify-node.mjs` を単独実行する |
| `All` | `-Pdistribution clean verify` で通常回帰と配布試験を1回ずつ実行し、既存のCIレポート検査を両方に適用する。続けてPhase1単独、Nodeを実行する。失敗した段階で停止する |
| `Distribution` | AllがFailsafeまで到達した後、入力とJAR・コンパイル済みクラスが一致する場合だけ配布全件を再実行し、配布用のCIレポート検査を行う。中断後に残る他の工程は別途実行する |

配布だけを再試行するときは、`All` の後、`Focus` や `Maven` の前に `Distribution` を実行する。通常のテストコンパイルで配布用のクラスが消えることがある。`Check` の `same inputs=True` は直近のAllと入力ファイルが一致することを示す。再試行に必要な生成物は `Distribution` が別途照合する。配布の再検証が必要で照合に失敗したときは `All` を実行する。

### 環境と初回準備

- このPCでは `build/tools/` の `jdk-21.0.13.1+2`、`apache-maven-3.9.11`、`node-v22.22.0-win-x64` を再利用する。ほかの環境ではJDK 21をJAVA_HOMEまたはPATHに設定し、Maven 3.9.11とNode.js 22.13以上をPATHで利用できるようにする。CIのNodeは22.22.0。
- Mavenは `-o` で `build/ci-m2` を参照する。ディレクトリが無い環境では既存のユーザーMavenキャッシュを使う。Phase1はプロジェクト内Mavenキャッシュ、ユーザーMavenキャッシュ、`build/deps` から固定ハッシュの依存を探す。共通コマンドはダウンロードを行わない。
- Windowsの旧版更新試験は、CIと同じSTEP05-5の `bc9c0f13c26c02c5744f14fd6957223d68240e0e` を別途ビルドした `build/previous-distribution/target/hanaawase-1.0.0.jar` を使う。既存PCでは `build/phase2-verification/step06/previous/target/` の同名JARも利用できる。
- 初回に不足するツールや依存だけを準備する。取得にはネットワークが必要。CIは従来どおりWrapperとOS別セットアップを使う。Ubuntuの外向き通信遮断試験はActionsの専用ネットワーク名前空間で実行する。WindowsでのキャッシュとChromium準備の例を示す。

```powershell
$env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $PWD 'build/ci-browsers'
.\mvnw.cmd -B -ntp '-Dmaven.repo.local=build/ci-m2' -Pdistribution test-compile
.\mvnw.cmd -B -ntp '-Dmaven.repo.local=build/ci-m2' -Pdistribution org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.classpathScope=test' '-Dexec.mainClass=com.microsoft.playwright.CLI' '-Dexec.args=install --only-shell chromium'
```

初回の `test-compile` では、テスト実行・パッケージ・配布検証に必要な全プラグインが揃わない場合がある。オフラインで不足した場合は、ログにある不足物と使用キャッシュを確認し、必要な取得に限ってオンラインで実行する。

### 検証記録とセッションの引継ぎ

- 実行中は `build/phase2-verification/runs/active.lock` を排他的に開き、終了時にハンドルを閉じる。共通コマンドは同期実行し、Maven、子JVM、Playwrightの終了を待つ。手動起動したサーバーは切替前にその端末でCtrl+Cを送り、終了を確認する。アプリのDBロックはアプリの既存処理が管理する。
- Maven本体のhomeは `build/phase2-verification/maven-home`、共通一時領域は `build/tmp/verification`。テスト固有のDB・home・tmpはpom.xml、build.ps1、各fixtureの専用領域を使う。テスト用DBパスをコマンドラインから指定する必要はない。通常配布アプリと開発用Web起動は実利用homeを使う。
- `runs/<日時>-<種別>/` の `status.txt`、`environment.log`、`commands.log`、`source.sha256`、実行別の標準出力・標準エラーを確認する。全回帰・配布検証ではJUnit XMLや配布レポートも退避する。Mavenの `clean` は `target/` を作り直す。手動実行の証拠は事前に専用領域へ退避する。
- 新しいセッションでは最新状態とGit差分を読み、`Check` で前回のAllと現在の入力を比較する。実行中断で `RUNNING` が残る場合はログとプロセスを確認する。対象工程・OS・ツール版と入力を確認して前回の合格範囲を引き継ぐ。Checkは合否を自動承認せず、Allは毎回全件を実行する。
- 新規の一時ファイル作成で拒否された場合は対象パスと実行主体を確認し、[STEP07-Aの調査記録](phase2-step07-a-results.md)第7節の手順で継承状態を比較する。書込み権限やセキュリティ設定の変更はスクリプトの対象外。

Windowsで切替前に残存を確認する例。共通検証の終了後に1行目が `False` となり、2行目で今回起動したプロセスが残っていないことを確認する。他の作業のプロセスも表示されるため、名前だけで終了させない。

```powershell
Test-Path -LiteralPath .\build\phase2-verification\runs\active.lock
Get-Process -Name java,javac,chrome-headless-shell -ErrorAction SilentlyContinue | Select-Object Id,ProcessName,Path
```

ローカル実行と実際のActions実行は、[STEP05-6成果報告](phase2-step05-6-results.md)で確認する。[Playwright Javaのブラウザ導入手順](https://playwright.dev/java/docs/browsers)

## 開発・検証環境の改善記録（2026-12-13）

STEP07-A（`931f1ed`）を基準に、ローカル検証を共通化した。実装工程の進捗は [最新状態](phase2-current-status.md) で管理する。

| 発生していた問題 | 対応と確認方法 |
|---|---|
| 端末のPATHにツールがなく、工程番号・ログ名・環境変数を含む長いコマンドを毎回組み立てていた | `scripts/verify.ps1` がプロジェクトの配置から実行先を解決する。設定は実行プロセス内に限定し、終了時に戻す。初回取得と毎回のオフライン検証を分けた |
| STEP07-Aで一部の生成先に書き込めなかった | 前工程の継承修正を引き継ぎ、Checkで生成先に一意な一時ファイルを作成して書込みとクローズを確認する。検証中は同一フォルダからの二重起動を排他する |
| Windowsの配布テストでCtrl+Cを送信しても20秒で子JVMが終了しなかった | 通常サンドボックス内で、専用コンソールと最小JVMを使って再現した。修正前はタイムアウト、子JVM起動直前にCtrl+C無視属性の継承を解除すると終了フックが実行され、終了コード130となった。`windows-console.ps1` で専用コンソール内に適用した。制限時間、Ctrl+C送信、正常終了ログ、終了コードとロック解放の判定を維持した。[WindowsのCtrl+C継承仕様](https://learn.microsoft.com/en-us/windows/console/setconsolectrlhandler) |
| PowerShell 5.1の標準エラー統合でSLF4J警告がPhase1を中断した | Phase1を専用PowerShellで同期実行し、標準出力と標準エラーを別々に記録して終了コードを判定する。依存ファイルのSHA-256照合も継続する |
| 直前の検証範囲や対象ソースが会話履歴に依存していた | 共通入口で実行情報とハッシュを記録する。Ubuntuの23スイートを共通ファイルに移し、変更前の定義と名称・順序の一致を確認した。Windowsで全スイートを探索するCIの仕組みを継続する |

### 検証結果と証拠

2026-12-13 00:56～01:42 JST、Windows PowerShell 5.1、JDK 21.0.13.1、Maven 3.9.11、Node 22.22.0。既存キャッシュを使い、外部ネットワーク制限付きの通常サンドボックス内で `All` が終了コード0で完了した。証拠は `build/phase2-verification/runs/20261213-005658-219-All/`。対象ファイルと実行コマンドは同所の `source.sha256` と `commands.log` に記録した。

- Maven通常33スイート668件、配布4スイート9件。失敗・エラー・スキップ各0。Java Playwright 1.58.0とChromium 145.0.7632.6による2件と、Windowsの旧版更新・復旧・ロック解放を含む。ブラウザの外部要求0件。配布試験のログ13本で正常終了を確認した。
- Phase1単独は62＋7,778＋164の8,004件成功。SLF4Jの既知警告は `phase1.stderr.log` に記録された。Nodeはデータとスキーマの2本が終了コード0、スキーマ12件成功。
- 実行中は別プロセスからの同時取得を拒否した。終了後は共通ロック、Java・javac・固定Chromiumのプロセスが0件。実利用DBのSHA-256は作業前後で一致し、付随ファイルも0件。実利用homeの `.hanaawase` は作成されなかった。
- 新規PowerShellでツール用の環境変数をクリアし、PATHをWindows標準の実行先に限定してプロジェクト配下の別ディレクトリから `Check` を実行した。前回のAllは `PASS`、入力一致は `True`。終了後の環境変数と作業ディレクトリの復帰を確認した。
- 同日01:43～01:53の `20261213-014329-237-Distribution` は配布4スイート9件が再合格し、通常回帰の再実行はなかった。`20261213-015310-040-Focus` は `CardSelectionTest` 16件が合格した。いずれも上記の `runs/` 配下に記録し、全回帰の件数には加算していない。
- 未知のテスト名を指定した `Focus` は実行前に拒否された。通常の `Focus` 後、入力は一致したが配布用クラス6ファイルがなくなり、`Distribution` は生成物の不一致を検出した。両方とも想定どおり終了コード1で停止し、共通ロックを解放した。
- ワークフローは既存のSnakeYAMLで重複キーを禁止して解析し、両OS、対象指定、検証ステップを確認した。Ctrl+Cの再現・修正比較、排他確認とYAML解析の記録は `build/phase2-verification/environment-console/` に置いた。
- Ubuntu実行と変更後のGitHub Actionsは次回承認済みのpush時に確認する。別Codexでの実証は次の切替時に、前セッション終了後の同一フォルダで `Check` と `Focus -Tests CardSelectionTest` を実行し、前回のAllの入力一致、対象件数、終了後のロック解放を確認する。

### Codexの設定範囲と推奨運用

- **プロジェクト共有**。このフォルダを使う各セッションは `AGENTS.md` と共通スクリプトを参照する。キャッシュと検証証拠はこのPCのGit除外領域にあり、別のチェックアウトでは準備が必要になる。
- **ユーザー設定**。同じCodex設定ディレクトリを使うセッションでは `config.toml` と `rules/*.rules` が共有される。過去の工程専用ルールは必要性を確認して整理する。作業ディレクトリに依存するスクリプトやMavenはその時点のプロジェクトコードを実行するため、シェル・ビルド全体への包括的な永続許可は避ける。[設定の優先順位](https://developers.openai.com/codex/config-basic/) · [コマンドルール](https://developers.openai.com/codex/rules/)
- **セッション**。推奨は `workspace-write`、外部ネットワーク制限、`on-request`。日常検証はサンドボックス内で進め、既存キャッシュで補えない取得等は必要時に対象を限定して承認を求める。起動時の指定や管理ポリシーが有効設定に影響する。切替時は前セッションの一時許可や環境変数を前提にしない。[承認とサンドボックス](https://developers.openai.com/codex/agent-approvals-security/) · [Windowsでの実行](https://developers.openai.com/codex/windows/)
