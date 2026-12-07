# Phase2 STEP05-1 実施結果

実施日：2026-12-07（日本時間）。担当：Codex。対象：Spring Boot導入・ブラウザ表示のみ。

**最終判定：STEP05-1完了。** DB準備済み・Phase2完成という判定ではない。P2-T31・32・63・64・65を含む受け入れ条件全体は未合格であり、下表の実装済み基盤の成功と区別する。STEP05-2には着手していない。

## 1. 目的・参照資料

Phase1のCLI・計算・JSON入力・SQLiteを維持し、DBに接続しないWeb表示・HTTP保護の基盤を追加する。

確認した資料：

- [開発方針・採用ルール](%23%20花札得点計算アプリ：開発方針と採用ルール.txt)
- [Phase1要件](phase1-requirements.md)、[機能仕様](phase1-functional-spec.md)、[計算設計](scoring-design.md)、[利用ガイド](phase1-guide.md)
- [Phase1テストケース](test-cases.md)、[STEP4結果](step4-test-results.md)、[STEP5結果](step5-test-results.md)、[サンプル案内](samples/README.md)
- [DB設計](db/DB設計.md)、札マスタCSV・SQL、db/migrations/001_add_game_tables.sql
- [Phase2要件](phase2-requirements.md)、[画面設計](phase2-screen-design.md)第5.0章、[システム設計](phase2-design.md)第2.1・5.2・12.1・12.6・13・14.3.1・14.5章
- [Phase2テストケース](phase2-test-cases.md)第2・4.31・4.32・4.63～4.69・6・7章、[CI説明](ci-setup.md)、README.txt

リポジトリ内のAGENTS.mdは検索で見つからなかった。既存の工程別結果文書に合わせ、本ファイルを新規作成した。要件・設計文書の受け入れ条件や過去結果は書き換えていない。

## 2. 変更前の環境・調査

基点commit：`d97b95ef1fd225bb8ba7b018ee2828bc3fef2a8d`。開始時の`git status --short`は空。commit・push・resetは実施していない。

| 対象 | 確認内容 |
|---|---|
| 構成 | src/main/java/jp/hanaawase配下のMain、scoring、io、rules、persistence。resourcesとWebパッケージは未作成だった |
| CLI | Main.main、run.ps1から明示DBパス・Actionで起動。build.ps1はjavacでコンパイルする |
| 計算 | RoundCalculator・CardMaster・役関連クラス。得点ルールは変更しない |
| 入力 | RoundJsonReaderのJackson 2、厳密な型・必須項目・構文・重複キー検証 |
| DB | SqliteDatabaseが明示パスのJDBC接続・トランザクションを管理。Spring Beanではない |
| 既存依存 | sqlite-jdbc 3.50.3.0、jackson-databind/core 2.21.4、annotations 2.21。CLIスクリプトはSLF4J 1.7.36を使用 |
| Javaテスト | ScoringVerification、ScoringContractVerification、PersistenceVerificationの3クラス。build.ps1 -Verifyが実行入口 |
| CI | Ubuntu・Java 21でMaven verify、その後PowerShellでbuild.ps1 -Verify。変更していない。今回GitHub上の実行は未実施 |
| DBファイル | db/hanafuda_cards.dbが比較対象。build内には過去の検証用DB等が既存。今回のWebはそれらにも接続しない。新しいCLI検証はbuild配下の専用DBのみ |
| 導入時の影響点 | mainクラスの複数化、CLIのjavacにSpringソースが混ざること、Jackson 2/3・SLF4Jの依存差、自動ログイン、自動DB準備、外部待受け |

変更前に実施：

| コマンド | 結果・証拠 |
|---|---|
| powershell.exe -NoProfile -ExecutionPolicy Bypass -File ./build.ps1 -Verify | 合格。既存62＋契約7,778＋SQLite結合164＝8,004件。[baseline-java.log](build/phase2-verification/step05-1/baseline-java.log) |
| Mavenの既存POMでverify（offline、build/ci-m2） | BUILD SUCCESS。[baseline-maven.log](build/phase2-verification/step05-1/baseline-maven.log)。当時MavenにはJUnitテストがなく、Java検証実行は上行で別確認 |
| Get-FileHash db/hanafuda_cards.db -Algorithm SHA256 | 下記の変更前ハッシュを取得。Javaテストより先に保存 |

直接の`./build.ps1`実行はPowerShellの実行ポリシーで拒否されたため、既存ガイドどおりプロセス単位の`-ExecutionPolicy Bypass`で再実行した。システムの実行ポリシーは変更していない。Nodeは変更前にはPATHになく未実施。既存Node検証ソースを変更せず、実行環境を取得後に回帰確認として実行した。

## 3. 実際の版・PC

| 項目 | 実測 |
|---|---|
| Java | Eclipse Temurin OpenJDK 21.0.12.1+1-LTS、64bit |
| Maven | Apache Maven 3.10.1、既存の.m2/wrapper/dists配下のmvn.cmdを使用。PATHには未登録 |
| Spring Boot / Tomcat / Security | 4.0.10 / 11.0.27 / 7.0.9 |
| Thymeleaf | 3.1.7.RELEASE（thymeleaf-spring6を含むBoot管理依存） |
| Jackson | Web：tools.jackson core/databind 3.1.8、CLI：com.fasterxml.jackson core/databind 2.21.4・annotations 2.21 |
| SQLite / SLF4J | JDBC 3.50.3.0維持。Maven解決SLF4J 2.0.20と既存CLI用1.7.36の両方でPhase1検証成功 |
| Node | 22.13.0、検証専用tools/node.exe。プロジェクトの依存・CIには追加しない |
| ブラウザ | Chrome 158.0.8127.91、Edge 158.0.4370.61。既存の実行ファイルをheadlessで使用 |
| OS | CIM Caption：Microsoft Windows 11 Pro、10.0.26300、26H2、UBR=9974。レジストリProductNameはWindows 10 Proのまま。winver画面による照合は未実施 |
| PC | HP ProBook 450 G6、Intel Core i5-8265U @ 1.60GHz、RAM 8,420,790,272 bytes。C空き374,873,219,072 bytes（計測時）。SSD種別・画面の物理条件は未取得 |

[environment.json](build/phase2-verification/step05-1/environment.json)にCIMの観測値を保存した。Node取得は通常環境で通信エラーになり、許可を得た実行で取得。CIM照会とヘッドレスブラウザ起動も権限を得て実施した。

## 4. 実装内容・範囲

- Boot parent/pluginを4.0.10に固定し、Web mainを明示。設計のMVC・Thymeleaf・Validation・Securityとテストスターターを導入。
- Phase1のJackson 2 BOMを固定し、Web標準Jackson 3と共存。既存Javaソース・期待値・DDL・DB・CI・dependencies.ps1・run.ps1は変更しない。
- CLI専用build.ps1の収集対象からwebパッケージだけを除外。従来のCLIはSpring依存のダウンロードやWeb起動を必要としない。
- `/startup`と`/startup/status`はS00を表示。状態は「DB未準備」。判定していない旨を明示し、READYや業務への続行ボタンを表示しない。正式なStartupState・Lifecycle・ReadinessGuardは未実装。
- `/`と設計上の業務GET名前空間はS00へ302誘導。未知URLは404。状態照会も現在はHTMLの表示基盤であり、READY照会APIの完成を示さない。
- 共通CSS・head/header/footerをローカル資源として配信。外部CDN・Webフォント・JavaScript依存なし。可変幅、折返し、通常フローのフッター、44px以上のリンク、キーボードフォーカスを整備。
- Spring SecurityのCSRFを有効のまま使用。欠落・不正は403。正当CSRFを通過した場合も、今回のすべての更新要求は503で停止する。これはSTEP05-1の閉じた入口であり、後続のUpdateCoordinatorやreadiness判定を実装したものではない。
- HTTPセッションはServletの標準機構・CSRFのセッション保管を使用。CookieはHttpOnly・SameSite=Lax、ループバックHTTPのためSecureなし、Cookieのみの追跡、ディスク永続化なし。自動ログイン・Basic認証・logout更新入口を無効にし、生成パスワードを出さない。HTTPセッションのアクセス時刻や既定timeoutは操作セッションの30分期限として扱わない。
- 固定文言のエラー画面で400/403/404/409/503と予期せぬ500を処理。MVC例外・バインド不正も同じ表示へ変換し、例外本文・入力値・SQL・スタックトレースを画面や通常のリクエスト例外ログへ転載しない。
- `127.0.0.1:8080`で待受け。0.0.0.0等へのアドレス上書きは、待受け前に拒否。HostとOriginを実際のループバック待受け先に限定し、CORS例外や転送ヘッダーの信頼を追加しない。
- JDBCスターター・JPA・DataSource Bean・DB用runnerを導入しない。SQL自動初期化はnever。Webのcomponent scanはweb配下のみで、既存DB・管理記録を準備・参照・更新しない。

テスト専用のフォーム・セッション・例外発生Controllerはsrc/testのみ。配布対象のmainソースに診断用更新機能やCSRF発行入口は追加していない。実際の業務フォーム・操作トークンは後続工程の担当。

## 5. 変更ファイルと理由

削除ファイルはない。

| ファイル | 区分 | 内容・理由 |
|---|---|---|
| pom.xml | 変更 | Boot 4.0.10・設計スターター・Web起動main・Jackson 2固定 |
| build.ps1 | 変更 | Phase1専用javacからwebソース・テストだけを除外し従来CLIを維持 |
| src/main/java/jp/hanaawase/web/WebApplication.java | 追加 | CLIとは別のBoot起動クラス・自動ユーザー生成除外 |
| src/main/java/jp/hanaawase/web/config/WebConfig.java | 追加 | 非ループバック待受け設定を起動前に拒否 |
| src/main/java/jp/hanaawase/web/config/SecurityConfig.java | 追加 | CSRF・Host/Origin保護・未準備時の更新拒否 |
| src/main/java/jp/hanaawase/web/controller/StartupController.java | 追加 | S00表示・業務GETの起動画面誘導 |
| src/main/java/jp/hanaawase/web/controller/WebExceptionHandler.java | 追加 | Servlet/Securityのエラーを固定文言で表示 |
| src/main/java/jp/hanaawase/web/controller/WebControllerAdvice.java | 追加 | MVC例外を安全な表示とHTTP状態へ変換 |
| src/main/resources/application.properties | 追加 | 待受け・graceful shutdown・Cookie・初期化禁止・エラー設定 |
| src/main/resources/templates/startup.html | 追加 | S00の未準備表示 |
| src/main/resources/templates/error.html | 追加 | 共通エラーと安全な固定戻り先 |
| src/main/resources/templates/fragments/common.html | 追加 | 共通head/header/footer |
| src/main/resources/static/css/common.css | 追加 | ローカルCSS・可変幅・44px・フォーカス |
| src/test/java/jp/hanaawase/web/WebFoundationTest.java | 追加 | 実HTTP・CSRF・セッション・表示・例外の結合検証10件 |
| src/test/java/jp/hanaawase/web/config/WebConfigTest.java | 追加 | 待受け上書き拒否の単体検証1件 |
| README.txt | 変更 | 最新実施記録と起動手順の参照先を追加 |
| phase2-step05-1-results.md | 追加 | 本実施記録・未実施項目・申し送り |

build/phase2-verification/step05-1配下にはログ、専用DB、スクリプト、ブラウザ専用プロファイル、スクリーンショットを保存。buildとtargetは既存のgitignore対象であり、上表のソース変更とは分ける。過去の検証物・既存未コミット変更の破棄は行わない。

## 6. 実行コマンド

すべてプロジェクトルートを作業ディレクトリにした。以下の変数は当環境で実際に解決したMaven。

```powershell
$maven = 'C:\Users\academia\.m2\wrapper\dists\apache-maven-3.10.1\0533dd77e4cdfed563aa13aebe806065f2920a12f2ab9be1d5ecae2042eae982\bin\mvn.cmd'
git status --short
git rev-parse HEAD
java -version
& $maven -version
Get-FileHash .\db\hanafuda_cards.db -Algorithm SHA256
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
& $maven --batch-mode --no-transfer-progress '-Dmaven.repo.local=build/ci-m2' verify
& $maven --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' verify
& $maven --batch-mode --no-transfer-progress '-Dmaven.repo.local=build/ci-m2' dependency:build-classpath '-Dmdep.outputFile=build/phase2-verification/step05-1/maven-classpath.txt'
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build\phase2-verification\step05-1\maven-regression.ps1
& .\build\phase2-verification\step05-1\tools\node.exe samples/verify-data.mjs
& .\build\phase2-verification\step05-1\tools\node.exe db/verify-schema.mjs
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\phase2-verification\step05-1\cli-check.db -Action init
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\phase2-verification\step05-1\cli-check.db -Action players
java '-Duser.home=C:/project/hanaawase/build/phase2-verification/step05-1/home' -jar target/hanaawase-1.0.0.jar --logging.file.name=build/phase2-verification/step05-1/final-server.log
# 別ターミナルで実施（上のサーバーを起動したまま）
& .\build\phase2-verification\step05-1\tools\node.exe build/phase2-verification/step05-1/http-probe.mjs
netstat -ano -p tcp
# サーバー起動ターミナルで Ctrl+C。以下は非ループバック起動拒否の試験
java '-Duser.home=C:/project/hanaawase/build/phase2-verification/step05-1/home' -jar target/hanaawase-1.0.0.jar --server.address=0.0.0.0
git diff --check
```

ヘッドレス表示は`tools/node.exe build/phase2-verification/step05-1/browser-probe.mjs`で専用プロファイルを作り、既存Chrome/Edgeを起動した。Playwrightは導入していない。スクリプトは作成したブラウザだけを終了し、利用中のブラウザ・他のJavaプロセスは停止していない。

Maven依存下の回帰スクリプトは、上記classpathとtarget/classes・target/test-classesで既存3検証クラスを実行する。契約fixtureと新規DBは同専用領域内に生成。従来のbuild.ps1が生成するbuild/scoring-fixtures.tsvを固定入力として使用した。

## 7. 検証結果と証拠

証拠ルート：[build/phase2-verification/step05-1](build/phase2-verification/step05-1)。ローカルの検証物であり、GitHub Actions artifactではない。

| 検証 | 結果 | 証拠 |
|---|---|---|
| 最終Maven verify | 合格、JUnit 11件、失敗0・エラー0・skip0。offlineの依存解決・ビルドも成功 | [final-maven.log](build/phase2-verification/step05-1/final-maven.log)、target/surefire-reports |
| Boot初回導入 | 合格、ビルド後に起動・Ctrl+C停止を確認してから画面実装へ進んだ | [boot-build.log](build/phase2-verification/step05-1/boot-build.log)、実行セッションの起動・停止出力 |
| 最終版の起動・終了 | 合格、PID 27696・8080起動、Ctrl+C後Graceful shutdown complete。停止後8080のLISTENなし | [final-server.log](build/phase2-verification/step05-1/final-server.log)、[listening.txt](build/phase2-verification/step05-1/listening.txt)。PTY外側はCtrl+Cにより終了コード1を返したが、JVMはshutdown hookを完了した |
| 待受け制限 | 合格、netstatは127.0.0.1:8080のみ。0.0.0.0指定はexit 1、Tomcatの待受け開始前に拒否。ポート競合なし | listening.txt、[rejected-address.log](build/phase2-verification/step05-1/rejected-address.log)、WebConfigTest |
| 最終JARのHTTP | 合格、S00/status/CSSは200、/・/gamesは302→/startup、未知URL404、不正CSRFの/games POST403 | [final-http.json](build/phase2-verification/step05-1/final-http.json) |
| CSRF・セッション | 基盤合格。欠落/不正403、正当CSRFでも503、別ブラウザCookieでは403。PUT/PATCH/DELETEも同様。Cookie属性・同一Cookie共有・別Cookie独立・URLセッションID拒否を確認 | WebFoundationTest、final-maven.log |
| 共通エラー | 基盤合格、400/403/404/409/503/500。例外・型変換エラーの安全な表示、SQL等のテスト用markerが本文・最終テストログに含まれないことを確認 | WebFoundationTest、final-maven.log |
| Host/Origin | 合格、異なるHost400・Origin403、任意CORS許可なし | WebFoundationTest |
| 従来のPhase1回帰 | 合格、8,004件（62＋7,778＋164）。期待値変更なし | [regression-java.log](build/phase2-verification/step05-1/regression-java.log) |
| Maven依存関係下のPhase1回帰 | 合格、同じ8,004件。Jackson 3・SLF4J 2の共存による既存処理の破損なし | [maven-regression.log](build/phase2-verification/step05-1/maven-regression.log)、[maven-classpath.txt](build/phase2-verification/step05-1/maven-classpath.txt) |
| run.ps1 | 合格、専用の未使用cli-check.dbへinit、playersで空配列。既存の引数・起動方法を維持 | [cli-init.log](build/phase2-verification/step05-1/cli-init.log)、[cli-players.log](build/phase2-verification/step05-1/cli-players.log) |
| Nodeサンプル | 合格、48枚CSV/SQL/SQLite一致・正常4・不正12・役41 | [node-data.log](build/phase2-verification/step05-1/node-data.log) |
| Node DB制約 | 合格、12項目。実DBはreadOnly、更新fixtureはメモリ内。8テーブル・user_version=1・48枚維持 | [node-schema.log](build/phase2-verification/step05-1/node-schema.log) |
| 外部CDN | 合格、HTML/CSSに外部依存なし、ブラウザのページ要求はすべて127.0.0.1 | chrome-requests.json、edge-requests.json |
| Git整合性 | git diff --check成功。行末変換の案内のみ、空白エラーなし | 作業セッション出力、ソース差分 |

CLI実行の既存SLF4J NOP警告、Node22のnode:sqlite実験機能警告、SpringテストのMockito動的agent警告を観測した。いずれも検証失敗ではなく、警告を消すための無関係な依存変更は行っていない。Springテストの機構以外に独自mockや障害hookを本番へ追加していない。

## 8. ブラウザ確認と受け入れ条件の対応

実際のインストール済みChrome・Edgeをheadlessで使用。CSS viewport 768×800、1024×768、1280×800、DPR=1、100%。S00と404エラー画面×各ブラウザ×3条件＝12組が成功した。

[browser-results.json](build/phase2-verification/step05-1/browser-results.json)にviewport、DOM寸法、フォーカス、スクロール、browser実版、各PNG名を保存。[browser.log](build/phase2-verification/step05-1/browser.log)に集計を保存。S00の操作要素はなし。共通エラーの戻るリンクは143.625×47.984375 CSS px、TabフォーカスとEnter移動が成功。全条件で横方向のはみ出しなし、フッターへ到達可。撮影した表示も確認した。HTTPだけの確認とは区別するが、通常ウィンドウを操作した手動試験ではない。

| ケースID / 受け入れID | 今回の基盤部分 | ケース全体の判定・未実施部分 |
|---|---|---|
| P2-C31-01 / P2-T31 | S00・共通エラーの固定3viewport表示は合格 | 全体は未実施。S01～S13・D01～D05、255文字人物名、48枚・4ボタン、1920画面・200%手動確認を含めていない |
| P2-C31-02 / P2-T31 | Chrome/Edgeの上記12組、44px・フォーカス・スクロールは合格 | 全体は未実施。業務画面の空/処理中/正常/失敗、通常ウィンドウの実機手動確認は後続 |
| P2-C32-01 / P2-T32 | エラーのTab/Enter・可視フォーカスのみ基盤合格 | ケース全体は未実施。札のマウス/Space選択、無効札、月別エラー、ダイアログ復帰なし |
| P2-C32-02 / P2-T32 | 共通HTTPエラー・日本語・内部情報非表示は基盤合格 | 全体は未実施。実保存中/完了/失敗、人物入力エラー、再送・未保存状態の表示は未実装 |
| P2-C32-03 / P2-T32 | 対象基盤の機能確認のみ | 未実施。性能用DB、48画像、20値・p95・最大値、DB競合測定は担当工程へ |
| P2-C63-01～03 / P2-T63 | CSRFと業務更新非公開を別途基盤検証 | 3ケース全体は未実施。UpdateCoordinator・全更新の最大1件・読取りと発行の同期はSTEP05-2以降 |
| P2-C64-01 / P2-T64 | HTTP Cookie共有/別Cookie独立・属性は基盤合格 | 全体は未実施。session/start・単一所有・実タブ間の業務操作は未実装 |
| P2-C64-02～05 / P2-T64 | HTTPセッション設定だけが今回の前提 | 未実施。Clock・lastUsedAt・30分境界・処理中/UNKNOWN・NEW/EDIT終了はSTEP05-2以降 |
| P2-C65-01 / P2-T65 | CSRF欠落/不正403、正当CSRFでも更新503、別Cookie拒否は基盤合格 | 全体は未実施。操作トークン・所有・種別/対象/revision/世代の独立検証は未実装 |
| P2-C65-02～04 / P2-T65 | 任意URLを戻り先として受け付けず、未知URL404の基盤は確認 | ケース全体は未実施。二重実行・rollback・訂正フォーム・人物名XSS・他所有の照会は未実装 |
| P2-C09～11の各ケース / P2-T09～11 | 共通エラー・CSS・型不正400の基盤だけを用意 | 未実施。実業務フォーム・月別0/2/4検証・1/3保留はSTEP07 |
| P2-C66～69の各ケース / P2-T66～69 | CSRF・HTTPセッションの前提を用意 | 未実施。操作記録・失効・遅着・UNKNOWN・再起動と旧POST判定は後続 |
| P2-C40～47・55～58等の起動/DB/ロック | S00の表示基盤だけ | 全ケース未実施。DB・Lifecycle・利用記録・復旧・共通ファイルロックは今回未実装 |

受け入れ条件P2-T31・32・63・64・65を「合格」に変更していない。他のP2-T01～76も今回の基盤成功で全体合格とはしない。設計207ケースの合格件数へJUnit11件や表示12組を足していない。

## 9. 実データDBの非更新

対象：`C:\project\hanaawase\db\hanafuda_cards.db`。

| 時点 | SHA-256 |
|---|---|
| 変更前（既存テスト実行前） | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |
| 変更後（回帰・Web・CLI検証後） | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |

**完全一致。** [db-before.txt](build/phase2-verification/step05-1/db-before.txt)、[db-after.txt](build/phase2-verification/step05-1/db-after.txt)。実DBの初期化・更新・削除・再作成は行っていない。スキーマ・DDL・札マスタの変更もない。対象外DBの変換機能は追加していない。

最終ビルドJAR SHA-256：`84C5C6E8AB08B8A1AFDB444393287A709993A3D65C8A71051BD9466D86EFB3F0`。通常のMaven成果物であり、配布・オフライン・専用コマンドを含むSTEP05-6の完成品という意味ではない。

## 10. 問題・制約・実装上の判断

| 項目 | 内容・扱い |
|---|---|
| 設計と既存実装の重大な矛盾 | 今回の実装を保留する必要のある仕様矛盾は検出しなかった。設計内の「追加予定」と実装済み機能は区別した |
| OS表記 | レジストリのWindows 10 ProとCIMのWindows 11 Proが不一致。CIM観測は記録したがwinverの目視は未実施。対応OS全体の合格にしない |
| Edge版 | テスト設計候補158.0.4370.45に対し、実機は158.0.4370.61。今回の実測は.61に限る。.45の合格や固定環境の完全一致とはしない。設計の固定候補の改訂判断は後続へ |
| 開発ツール | Maven/NodeはPATHにない。既存Mavenの絶対パスと専用Nodeで検証。システムPATHやグローバルインストールは変更していない |
| CSRFテスト | 本番には業務フォームがないため、src/testのフォームでCSRF保存・Cookie・受付を検証。実画面へのhidden項目接続はその実装時に必要 |
| 起動状態 | 正式な状態機械を仮実装せず、S00で未準備を固定表示。Web基盤の起動成功とDBのREADYを区別する。再読込で初期化しない |
| 診断ログ | 通常のリクエスト例外は固定表示へ変換。非ループバック起動拒否のBoot診断ログにはフレームワークのスタックがあるが、業務SQL・Cookie・操作トークンを入力/出力していない。開発起動ログにはJAR所在等の通常の起動情報が含まれる |
| 未実施・実施不能 | 正式CI、配布用JAR検証、Playwright、物理通信遮断、200%手動ズーム、1920通常画面、実戦・性能、未実装業務画面・後続共通制御は未実施。今回実施したoffline Mavenは、全機能のオフライン受け入れ合格を示さない |
| 最終不合格 | STEP05-1の実装済み範囲に未解決の不合格なし。初回の実行ポリシー拒否・Node通信エラー・HTTPプローブのPowerShell引用符エラーは方法を修正して成功を確認 |

## 11. 利用者による起動・停止確認（VS Code・PowerShell）

1. VS Codeで`C:\project\hanaawase`を開き、ターミナル→新しいターミナルでPowerShellを選ぶ。
2. 下記を実行する。MavenがPATHにある場合は`$maven = 'mvn.cmd'`でもよい。初回依存取得にはネットワークが必要。

```powershell
Set-Location C:\project\hanaawase
$maven = 'C:\Users\academia\.m2\wrapper\dists\apache-maven-3.10.1\0533dd77e4cdfed563aa13aebe806065f2920a12f2ab9be1d5ecae2042eae982\bin\mvn.cmd'
& $maven --batch-mode --no-transfer-progress '-Dmaven.repo.local=build/ci-m2' verify
# BUILD SUCCESSを確認してから起動
java -jar .\target\hanaawase-1.0.0.jar
```

3. `Tomcat started on port 8080 (http)`と`Started WebApplication`を確認する。8080が使用中なら失敗ログと`netstat -ano -p tcp`でPIDを確認し、他プロセスを勝手に停止しない。
4. 同じPCのChromeまたはEdgeで **http://127.0.0.1:8080/startup** を開く。`localhost`別名は今回のHost許可に含めない。
5. 「S00 · 起動準備」「DB未準備」「保存データの準備・確認は、まだ利用できません」を確認する。再読込してもDBを準備しない。http://127.0.0.1:8080/unknown-screen は404エラーと「起動画面へ戻る」を表示する。
6. 現段階でWebの人物管理・試合開始・取り札入力・計算保存・履歴は利用できない。DBが壊れているという判定でもなく、準備・検証工程が未実装のため停止している。
7. 起動したPowerShellへ戻り **Ctrl+C**。`Graceful shutdown complete`とプロンプト復帰を確認する。ブラウザを閉じるだけでは終了しない。

Mavenから直接起動する場合は、同じフォルダーで`& $maven '-Dmaven.repo.local=build/ci-m2' spring-boot:run`を使用する（停止時にcmd側の確認が出たら当該起動だけを終了する）。手順上は上記の`java -jar`を推奨する。

既存CLIの回帰だけなら従来どおり：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
```

実際のCLI表示を試すなら、新しい専用DBだけを明示する。以下の`cli-demo-new.db`が既に存在する場合、initは上書きせず失敗するので別の未使用名を使う。実データDBをinitへ指定しない。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\cli-demo-new.db -Action init
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\cli-demo-new.db -Action players
```

## 12. STEP05-2への申し送り

- WebからPhase1を接続する前にUpdateCoordinator、単一操作所有者、独立したClock/lastUsedAt/30分期限、操作トークン・revision・世代、NEW/EDIT・操作記録を担当範囲で実装・検証する。
- 現在の全更新503の閉じた入口を、共通受付と正式readinessへ段階的に接続する。CSRF成功だけで業務更新を許可しない。GETによるフォーム/操作トークン発行も共通更新制御との契約を守る。
- 実業務フォームではThymeleafのCSRF項目を接続し、操作トークンとの独立検証を行う。HTTPセッションを操作所有者・期限として代用しない。今回のtest-only Controllerを本番へ移さない。
- S00はDB非依存の表示基盤。STEP05-3/04のロック・DB準備・利用記録・正式ReadinessGuardが完成するまでREADYを出さない。STEP05-2だけでDB自動作成を有効にしない。
- Jackson 2の厳密JSON仕様とCLI検証を維持する。今回は従来classpath/Maven依存の両方で既存8,004件が成功したが、個別サービスをWebへ接続した結果は別に検証する。
- 共通エラーの409/503は表示基盤のみ。実際の競合・古い改訂・一時DB障害等を担当工程で結び付ける。
- P2-C63～69の未実施部分と各業務Controllerへの接続を引き継ぐ。画面表示はS01以降の実装ごとに固定viewportを再確認する。通常ウィンドウ・200%・実戦・性能・最終受け入れは対応工程で実施する。
- 正式Playwright/固定browser/CI・配布/オフラインはSTEP05-6。今回の一時CDPスクリプトは正式テスト基盤ではない。

## 13. STEP05-1完了条件の最終判定

| 条件 | 判定 |
|---|---|
| Spring Boot導入・Mavenビルド | 完了、4.0.10固定・11自動テスト成功 |
| 正常起動・終了 | 完了、実プロセスの起動とgraceful shutdown・待受け終了を確認 |
| 基本画面・S00表示基盤 | 完了、Chrome/Edgeの3viewportとHTTPで確認 |
| DB未準備をREADYにしない | 完了、未準備の固定表示・業務GET誘導・更新停止 |
| CSRF・HTTPセッション・共通エラーの基盤 | 完了、実HTTPとtest-onlyフォーム等で検証。業務条件は未合格 |
| ループバック限定 | 完了、設定・起動前拒否・Host/Origin・実待受け確認 |
| Phase1 CLI維持・既存テスト成功 | 完了、従来/Maven依存の両経路8,004件・Node・run.ps1確認 |
| 実DB非更新 | 完了、変更前後SHA-256一致 |
| 対象テスト・未実施・制約の記録 | 完了、本書のケース対応・証拠・未実施項目に記録 |
| 後続工程の先行実装なし | 完了、共通業務制御・DB準備・ロック・復旧・個別機能は未着手 |
| 実施結果・利用手順・申し送り | 完了、本書とREADME参照先を整備 |

以上はSTEP05-1の工程完了判定であり、P2-T01～76の全体合格やMVP完成判定ではない。
