# GitHub Actions CI 導入報告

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

Windowsで配布検証を再実行する際は、STEP05-5のコミット`bc9c0f13c26c02c5744f14fd6957223d68240e0e`から別ディレクトリで作成したJARの絶対パスを`$previousJar`へ設定する。以下はリポジトリルートで実行する。

```powershell
$env:PLAYWRIGHT_BROWSERS_PATH = Join-Path $PWD 'build/ci-browsers'
.\mvnw.cmd -B -ntp '-Dmaven.repo.local=build/ci-m2' -Pdistribution org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.classpathScope=test' '-Dexec.mainClass=com.microsoft.playwright.CLI' '-Dexec.args=install --only-shell chromium'
$env:PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = '1'
.\mvnw.cmd -B -ntp '-Dmaven.repo.local=build/ci-m2' -Pdistribution "-Dhanaawase.previousJar=$previousJar" clean verify
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-ci-reports.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-ci-reports.ps1 -Distribution
```

ローカル実行と実際のActions実行は、[STEP05-6成果報告](phase2-step05-6-results.md)で確認する。[Playwright Javaのブラウザ導入手順](https://playwright.dev/java/docs/browsers)
