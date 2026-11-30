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
