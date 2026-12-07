# Phase2 STEP05-2 実施結果

## 作業A：Phase1との接続・回帰テスト

実施日：2026-12-07、日本時間。担当：Codex。**作業Aは完了。STEP05-2全体は未完了であり、作業B～Dには着手していない。** 業務更新URLやWeb入力・保存機能は追加していない。

### A-1. 作業前の状態と参照文書

開始commit：`b98fd57134d39ae61327ab6aeb68ef2d0d97d31c`（phase2_Step05-1_1）。開始時`git status --short`は空。STEP05-1の成果物はコミット済みで、今回commit・push・resetは行っていない。リポジトリ内AGENTS.mdは検索で見つからなかった。

確認した資料は以下の最新版。受け入れ条件・採用ルール・固定期待値は変更していない。

- [開発方針と採用ルール](%23%20花札得点計算アプリ：開発方針と採用ルール.txt)
- [Phase1要件](phase1-requirements.md)、[機能仕様](phase1-functional-spec.md)F-03～18、[計算設計](scoring-design.md)、[利用ガイド](phase1-guide.md)
- [既存テストケース](test-cases.md)、[STEP4結果](step4-test-results.md)、[STEP5結果](step5-test-results.md)、samples/README.md・manifest.json・固定期待値
- [Phase2要件](phase2-requirements.md)、[画面設計](phase2-screen-design.md)、[システム設計](phase2-design.md)第3・4・12・13.1・14.3.2・14.5章
- [Phase2テストケース](phase2-test-cases.md)のQ/ALL定義、P2-C17・70・71、工程対応・専用テスト領域の規定
- [DB設計](db/DB設計.md)、既存SQL、[STEP05-1実施記録・申し送り](phase2-step05-1-results.md)、README・pom.xml・build/run/dependencies.ps1・CI設定

| 調査対象 | 既存実装・今回の扱い |
|---|---|
| CLI | Main.main/Main.execute、run.ps1。明示DBパスが必須。CLIはSpring不要のまま維持 |
| マスタ・札点 | CardMaster・CsvCardMasterReader・CardPointCalculator。48枚・264点・固定ID対応を維持 |
| 役 | Yaku・YakuDetector・YakuPointCalculator。全16役、五光/四光・表菅原、七短/六短、のみ/花見/月見の4除外規則を維持 |
| 入力 | RoundJsonReaderの厳密JSON検証、RoundCalculatorの人物/枠/48枚/重複検証。人工配分も従来どおり許容し、月別偶数検証は追加しない |
| 親 | DealerRotation.seatNo、GameModelsのdealer/nextDealer。回戦番号によるA→B→C固定で、得点・順位から決定しない |
| 計算・集計 | RoundCalculatorは無状態。GameServiceが保存・再計算照合・枠累計・同順位・人物平均/役履歴・代打等を担当 |
| DB | SqliteDatabaseの接続ごとのFK ON・busy_timeout=5000・BEGIN IMMEDIATE・commit/rollbackを再利用。GameServiceのコンストラクタは既存DBのマスタを読取り確認する |
| Web | WebConfig、SecurityConfig、S00、共通エラー。現在はDB未準備、正当CSRFでも更新503。ControllerからDB更新しない |
| 検証 | 独自mainのScoringVerification・ScoringContractVerification・PersistenceVerificationは、変更前のMavenだけでは実行されない。設計13.1に従いJUnitから接続する |
| DB状態 | 102,400 bytes、更新日時2026-11-26T07:29:41.1323964Z。journal/wal/shmは開始時不存在。比較はA-8に記録 |

環境はJava Temurin 21.0.12.1+1-LTS、Maven 3.10.1、Spring Boot 4.0.10、SQLite JDBC 3.50.3.0。CLI用Jackson 2.21.4・SLF4J 1.7.36と、Boot側Jackson 3・SLF4J 2の構成はSTEP05-1から変更していない。Node 22.13.0はSTEP05-1の専用実行ファイルを再利用。依存関係の追加・更新、CI変更はない。

**変更前の基準結果：**

| 実行 | 結果 | 証拠（build/phase2-verification/step05-2-A配下） |
|---|---|---|
| Maven verify | 既存Web基盤JUnit11件成功、BUILD SUCCESS。Phase1 main検証の自動実行はまだなし | [baseline-maven.log](build/phase2-verification/step05-2-A/baseline-maven.log) |
| build.ps1 -Verify | 62＋7,778＋164＝既存8,004件成功 | [baseline-java.log](build/phase2-verification/step05-2-A/baseline-java.log) |
| samples/verify-data.mjs | マスタ48枚、正常4、不正12、役期待値41成功 | [baseline-node-data.log](build/phase2-verification/step05-2-A/baseline-node-data.log) |
| db/verify-schema.mjs | 12項目成功。実DBは読取り専用、更新fixtureはメモリ内 | [baseline-node-schema.log](build/phase2-verification/step05-2-A/baseline-node-schema.log) |

### A-2. CLIとSpringの接続構成

本番ソースの変更は設計配置の`web/config/WebConfig.java`だけ。既存クラスの変更や計算ロジックの複製はしていない。

| 経路 | 使用する共通クラス |
|---|---|
| CLI | Main → GameService → SqliteDatabase / RoundCalculator |
| Springの計算接続 | ObjectProvider&lt;RoundCalculator&gt;.getObject(検証済みCardMaster) → 同じRoundCalculator |
| Springのサービス接続 | ObjectProvider&lt;GameService&gt;.getObject(明示した専用DBのPath) → 同じGameService・SqliteDatabase |

WebConfigに2つの**prototype Bean定義**を追加した。標準起動ではインスタンスを生成せず、CSVもDBも読まない。マスタの既定値・DBパスBean・自動作成・自動選択を用意しない。テストは専用DBを既存Phase1のinitializeで準備し、明示的にプロバイダへ渡す。これはWebのDB初回準備機能ではない。

テストコンテキスト内の生成観測で、起動終了時点のRoundCalculator/GameService生成数0を確認した。`hanaawase.database-path`に未使用テストパスを設定しても、ファイルが作成されずS00はDB未準備を維持する。GameServiceを明示生成したときの既存マスタ読取りはDBのバイト列を変更せず、不在パスを渡してもファイルは作られない。

prototypeは依存生成の方法であり、readiness・所有・排他・操作許可を保証するものではない。本番でのGameService生成・保持は、後続Lifecycleが検証済みDBを確定しREADYになった後の責務。今回Controllerにはサービスを注入せず、業務用Webエンドポイントも公開しない。WebGameFacadeは共通更新制御等が未完成のため先行実装しない。

### A-3. 変更ファイルと理由

| ファイル | 区分 | 内容・理由 |
|---|---|---|
| src/main/java/jp/hanaawase/web/config/WebConfig.java | 変更 | マスタ/DBを明示した場合だけ既存計算・サービスを生成するBean定義 |
| pom.xml | 変更 | SurefireのテストJVM user.homeを専用領域へ隔離。プラグイン版はBoot管理のまま |
| src/test/java/jp/hanaawase/web/Phase1Fixtures.java | 追加 | build.ps1と同等のfixture生成、ケース別専用領域の準備。固定期待値をそのまま使用 |
| src/test/java/jp/hanaawase/web/Phase1RegressionTest.java | 追加 | 既存main検証3クラスをJUnit/Mavenから実行するブリッジ |
| src/test/java/jp/hanaawase/web/Phase1ConnectionTest.java | 追加 | 実Spring Bootコンテキストからの共通計算・サービス・CLI一致・未準備維持の3テスト |
| src/test/java/jp/hanaawase/web/Phase1CandidateExchangeTest.java | 追加 | 月別偶数の計算fixtureで候補11群の置換不変性102実行 |
| README.txt | 変更 | 作業A結果の案内、B～DとWeb業務が未実装であることを明記 |
| phase2-step05-2-results.md | 追加 | 作業Aの結果・未実施・作業Bへの申し送り |

今回の操作による削除なし。既存Phase1ソース・既存テスト/期待値・DDL・マスタ・実DB・run.ps1・build.ps1・dependencies.ps1・SecurityConfig・画面・GitHub Actionsは変更していない。新しいJUnit関連ソースは設計のwebテスト配下に置き、従来のCLI専用javacへJUnit/Spring依存を混ぜない。

開始時はクリーンだったが、最終差分確認時に対象外の`phase2-test-case_P2-C42、第6章修正内容.png`の削除差分が出現した。今回のツール操作では削除しておらず、変更元は不明。作業中に生じた外部差分としてそのまま保持し、作業Aの変更ファイルや検証結果には含めない。復元・上書きは行っていない。

テストJVMのuser.homeは`build/phase2-verification/step05-2-A/junit-home`。新規JUnitのDB・fixtureは同領域の各テストクラス名/run-<一意ID>配下へ分離した。従来build.ps1の検証は既存どおりbuild内の新規step5-<一意ID>等を使用。実利用user.home・DBに試験データを書かない。build/targetの証拠・生成物は既存gitignoreの対象。

### A-4. 既存テストの網羅性確認

| 既存確認 | 網羅内容・今回の判断 |
|---|---|
| 役固定fixture41件 | 16役の成立/不成立、柳短冊の対象外、短冊枚数境界・除外を固定期待値で確認 |
| 必須札と余分な札784件 | 全16役について最小成立、必要札各1枚欠落、不関連札追加、1役1回 |
| 短冊組合せ1,024件 | 対象9枚の全512部分集合×柳有無。5/6/7/8/9枚、赤短/青短/くさの併算 |
| 光/鶯・飲み72件 | 光・鶯全64組合せ、花見/月見/のみ全8組合せ。五光・四光・表菅原・松桐坊主の独立扱い |
| 除外順序32件 | 全16役成立で並び回転×反転。加算11、除外5、470点を固定照合 |
| その他STEP4 | 不正札2,544、マスタ289、人物/枠/回戦23、決定的人工配分と変換3,000、CSV10。合計7,778件 |
| 保存等164件 | 8表/version1、入力・JSON境界、保存/修正/削除、累計・同着順位・人物平均/役履歴、固定親55件、所属保護、代打・復帰、rollback/競合、破損検出、別JVMのCLI |

全16役の成立・不成立・4除外・境界は既存検証で十分なため、同じ役判定テストを複製していない。明示的に不足していたALL-B/Cの固定ベクトル、Spring経由呼出し、候補11群の全置換・月別偶数fixtureを追加した。

**人工配分と月別偶数fixtureの区別：** 既存Phase1の1,000人工配分等は、同月1/3枚を含み得る計算単体・契約テストとして維持。今回のQ・ALL・候補置換は、テスト内で各人各月0/2/4枚かつ48枚一意を確認した計算用fixtureである。月別検証の本番実装やWeb正常入力・NEW/EDIT保存のテストではない。

### A-5. 追加テスト・固定期待値と実測

| 入力 | 札点実測 | 役点実測 | 回戦得点実測 | 判定 |
|---|---|---|---|---|
| Q | 88 / 83 / 93 | 90 / 0 / 40 | 140 / -135 / -5 | 固定期待値一致 |
| ALL-A | 264 / 0 / 0 | 470 / 0 / 0 | 1116 / -558 / -558 | 固定期待値一致 |
| ALL-B | 0 / 264 / 0 | 0 / 470 / 0 | -558 / 1116 / -558 | 固定期待値一致 |
| ALL-C | 0 / 0 / 264 | 0 / 0 / 470 | -558 / -558 / 1116 | 固定期待値一致 |

全ケースで総和0。ALLの48枚担当者は16役成立・11役加算・5役（四光、表菅原、六短、花見、月見）除外。Springから生成した計算器と従来の直接生成結果が一致した。

専用DBのQについて、Spring生成のRoundCalculator結果とCLIのMain.execute→round-save結果を、3人の得点・全役・枠・枚数を含むPlayerScore全体で照合した。Spring生成GameServiceのsummaryとCLI保存直後のSummaryも完全一致。順位1/3/2、人物累計140、B平均-135.0、保存済み親Aを確認し、固定親1～12のA/B/Cを照合した。未登録パスのファイル自動作成なし、再接続読取りのDBバイト列不変も確認。

候補IDは3/4、7/8、11/12、15/16、19/20、23/24、27/28、31/32、35/36、39/40、46/47/48。

- 10組×3枠間×2!＋3枚群×3枠間×3!＝78実行。各候補月を2/2に分け、A/B・A/C・B/Cの全置換を確認（恒等置換を含む）。
- 藤島・桐島の全4枚同枠をA/B/Cで各作成し、群内全置換24実行。役成立を明示確認。上の2/2配分では両役の不成立を確認。
- 合計102実行すべてで、札点・成立/加算役・役点・回戦得点・枚数の結果不変。全48ID一意と月別偶数を前後で確認。
- 実物札の絵柄同一性は未確認。候補計算の成功を実物の同等性認定やWeb保存の合格にはしない。

### A-6. 最終結果・テストケースIDとの対応

| 検証 | 実測結果 | 証拠 |
|---|---|---|
| Maven verify | **JUnit119件、失敗0・エラー0・skip0、BUILD SUCCESS**。内訳：既存Web11＋既存検証ブリッジ3＋Spring接続3＋候補置換102 | [final-maven.log](build/phase2-verification/step05-2-A/final-maven.log)、target/surefire-reports |
| Mavenの既存検証ブリッジ | 3件のJUnit内部で既存62＋7,778＋164＝8,004件を実行。既存検証の失敗はJUnitへ伝播する | final-maven.logの各PASS出力 |
| build.ps1 -Verify | 従来経路でも8,004件成功。JUnit119件と内部8,004件を別々の独立件数として加算しない | [final-java.log](build/phase2-verification/step05-2-A/final-java.log) |
| fixture同等性 | Maven生成TSVとPowerShell生成TSVのSHA-256が一致：AE728DA780CFCC83BDEB19BB4C6A61669D7710F2642914F60D71B857184EE8FE | [fixture-comparison.json](build/phase2-verification/step05-2-A/fixture-comparison.json) |
| Nodeサンプル・DB検証 | マスタ48枚一致・正常4・不正12・役41、DB制約12項目成功 | [final-node-data.log](build/phase2-verification/step05-2-A/final-node-data.log)、[final-node-schema.log](build/phase2-verification/step05-2-A/final-node-schema.log) |
| run.ps1 | 専用cli-wrapper.dbをinit、playersで空配列、exit0。別プロセスの保存/再開/拒否は既存164件でも確認 | [cli-wrapper-init.log](build/phase2-verification/step05-2-A/cli-wrapper-init.log)、[cli-wrapper-players.log](build/phase2-verification/step05-2-A/cli-wrapper-players.log) |
| 起動時DB非生成 | Springコンテキスト起動時の計算器/サービス生成0、指定未使用DB・実利用管理領域を作らない、S00は未準備 | Phase1ConnectionTest、final-maven.log |
| STEP05-1維持 | 既存11件を変更せず再実行。CSRF欠落/不正403・正常CSRFでも503、HTTP Cookie/セッション、400/403/404/409/503/500、Host/Origin・待受け制限が成功 | WebFoundationTest、WebConfigTest、final-maven.log |

JUnitブリッジのScoringContractVerification等は従来同様に人工配分を含む。119件はPhase2の207設計ケースの合格件数ではない。

| Phase2ケースID / 受け入れID | 今回の基盤検証 | 条件全体で残るもの・判定 |
|---|---|---|
| P2-C17-01 / P2-T17 | Q・ALL各枠・既存回帰、Spring/CLIの計算一致は合格 | S06・Web保存接続は未実施。全体合格ではない |
| P2-C17-02～03 / P2-T17 | 既存の固定親55件・終了判定、接続テストの1～12親を確認 | 人物確認前の候補表示・NEW未作成等のWeb経路は未実施 |
| P2-C70-01 / P2-T70 | 全11候補群の月別偶数配分・枠間全置換78実行が計算層で合格 | NEW/EDITの入力・保存は未実施 |
| P2-C70-02 / P2-T70 | 藤島/桐島の成立24実行と2/2不成立、全役結果不変は計算層で合格 | 保存ID保持・Web修正経路は未実施 |
| P2-C71-01 / P2-T71 | 既存のID重複・未知・不足・JSON型/必須/重複キー拒否を回帰確認 | draft保持・Web直接POST・月別0/2/4・補集合は未実装 |
| P2-C71-02 / P2-T71 | Phase1の全48ID検証を回帰確認 | Webの同月1/3枚進行/保存拒否、NEW/EDITは未実施 |
| P2-T01～08・20～23・25～29・59～62の各ケース | 既存164件に含む人物・累計・順位・平均・保存/修正/削除・所属保護・代打/復帰の実装済みサービス部分を回帰確認 | 個別Web画面、一覧一括平均の追加、フォーム・基準状態・共通受付の結合は未実施。ケース全体合格にはしない |
| P2-T31～32・63～65の各ケース | STEP05-1のCSRF/HTTPセッション/共通エラーの既存11件が成功 | 今回ブラウザ表示は再実施していない。操作所有者・期限・共通排他・操作トークンはB以降 |
| P2-T18～19・30・48～54・63～69等 | 既存JDBCの二重保存拒否・rollback等は回帰の範囲で確認 | 共通更新・二重実行制御・操作記録・UNKNOWN・失効/遅着・照会はB～D。未実装条件は未実施 |
| P2-T33～36・72等 | 既存計算を維持したことのみ | 実物・実戦・Web通し・画像同等性・最終受け入れは未実施 |

P2-T01～76の未実装条件を合格へ変更していない。作業Aの内部テスト識別はJUnitメソッド名・動的テスト名を使用し、新しい受け入れ条件IDは作成していない。

### A-7. 実行コマンド

プロジェクトルートで実行。変更前・後にMaven、build.ps1、Nodeを実行した。初回接続確認に`test`、全候補追加後の最終確認に`verify`を使用した。

```powershell
Set-Location C:\project\hanaawase
$maven = 'C:\Users\academia\.m2\wrapper\dists\apache-maven-3.10.1\0533dd77e4cdfed563aa13aebe806065f2920a12f2ab9be1d5ecae2042eae982\bin\mvn.cmd'
git status --short
git rev-parse HEAD
java -version
& $maven -version
& $maven --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' verify
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
& .\build\phase2-verification\step05-1\tools\node.exe samples/verify-data.mjs
& .\build\phase2-verification\step05-1\tools\node.exe db/verify-schema.mjs
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\phase2-verification\step05-2-A\cli-wrapper.db -Action init
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\phase2-verification\step05-2-A\cli-wrapper.db -Action players
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build\phase2-verification\step05-2-A\db-snapshot.ps1 -OutputName db-after.json
git diff --check
```

`-o`は当環境の取得済み依存を利用するため。初回取得の環境では`-o`を外す。NodeやMavenのグローバルインストール、セキュリティ設定・PATHの変更は今回不要だった。

Mavenのfixture準備はJavaだけで完結する。MavenのPhase1検証実行はPowerShell/Nodeや事前のbuild.ps1実行に依存しない。確認用のfixtureハッシュ比較だけは両経路の出力を比較した。CIは既存どおりMaven後にbuild.ps1を実行するため、当面は意図して両経路で回帰を確認する。

### A-8. 実データDBと関連ファイルの比較

対象：`C:\project\hanaawase\db\hanafuda_cards.db`。

| 項目 | 作業前 | 作業後 |
|---|---|---|
| SHA-256 | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |
| bytes | 102400 | 102400 |
| 最終更新UTC | 2026-11-26T07:29:41.1323964Z | 2026-11-26T07:29:41.1323964Z |
| .db-journal / .db-wal / .db-shm | 3件とも不存在 | 3件とも不存在 |

**一致。実データDB・スキーマ・user_version・マスタを変更していない。**

初回`Get-FileHash`は既存オープンとの共有条件競合で読めず、開始時メタデータ[db-before.json](build/phase2-verification/step05-2-A/db-before.json)のSHA256はnullとなった。その直後、ソース変更前に`FileAccess.Read`＋`FileShare.ReadWrite`のストリームでSHA-256を取得し、上表の値を観測した。保持元プロセスは特定しておらず、プロセス停止・ロック解除・ファイル変更はしていない。

同じ読取り方法を専用[db-snapshot.ps1](build/phase2-verification/step05-2-A/db-snapshot.ps1)へ記録し、中間の再取得[db-before-shared.json](build/phase2-verification/step05-2-A/db-before-shared.json)と終了時[db-after.json](build/phase2-verification/step05-2-A/db-after.json)も同値であることを確認した。nullの初回ファイルをハッシュ取得成功の証拠として扱わず、共有モードで取得した観測と区別した。

### A-9. 問題点・未実施・実施不能・不合格

- 設計はSTEP05-2全体を一括記述しているが、今回の指示に従い作業Aだけを実施した。共通受付が未完成のため、本番WebGameFacadeや更新Controllerは作らない。これは仕様変更ではなく工程分割である。
- GameServiceを通常singleton Beanとして登録すると起動時にDBを読むため、明示引数付きprototypeとした。DB準備・全構造検証・READY判定・固定パス管理は後続責務のまま。既存GameServiceのマスタ読取りを正式DBライフサイクル検証の代用にしない。
- Mavenが独自Verificationを自動実行しない既存状態を、設計13.1のJUnitブリッジで解消した。既存のCI検証は削除せず、正式CIの実行・整理は未実施。
- 通常Get-FileHashの共有条件競合は上記方法で読取り確認できた。既存オープンの原因は未特定だが、比較は完了しており実データ操作に依存する未解決作業はない。
- 対象外PNGの削除差分が作業中に出現した（A-3）。今回のコード・テストに依存せず、復元せず保持した。
- 既存SLF4J NOP警告、Node22のnode:sqlite実験警告、SpringテストのMockito動的agent警告は引き続き観測。テストは成功しており、不必要な依存更新や警告抑止は行っていない。
- **未実施：** 作業B～D、単一所有・30分・NEW/EDIT・トークン・revision/世代・OperationStore・UNKNOWN、正式Lifecycle/DB準備/ファイルロック/記録/復旧、業務画面/HTTP保存、ブラウザ再検証、実物・実戦・性能、正式Playwright/CI。
- 作業Aの実装済み範囲に未解決の不合格はない。受け入れ条件全体・STEP05-2全体は未完了。既存仕様との重大な矛盾は検出していない。

### A-10. 作業Bへの申し送り

1. 共通更新制御・単一操作セッションをテスト用処理で実装する。今回のprototype Beanは排他や認可を提供しないため、直接の業務更新受付として使用しない。
2. HTTPセッションと操作所有者/Clock/lastUsedAt/30分期限を分離する。既存CSRF保護・正当CSRFでも未準備503の入口を維持する。
3. 本番のDBパスは後続Lifecycleの検証後に固定する。Controllerや任意リクエスト値からPathを渡さない。今回の明示パスは専用テストの接続確認であり、通常起動の自動DB準備へつながない。
4. NEW/EDIT・操作トークン・revision/世代は作業C、OperationStore/結果不明等は作業Dとして分離する。Aの成功だけで後続Web更新を公開しない。
5. Mavenでは既存8,004件がJUnitブリッジ3件の内部で動く。JUnit件数と内部件数を混同せず、fixture生成と既存期待値を維持する。
6. 候補置換102件は月別偶数の計算層のみ。NEW/EDIT・保存ID保持・画像/実物の同等性・月別不正のWeb拒否は担当工程で接続検証する。Phase1の人工配分・CLI仕様を月別偶数制約で変更しない。
7. P2-C17/70/71等の未実装部分と、P2-C63～69の本格検証を引き継ぐ。受け入れ条件全体は未合格のままとする。

### A-11. 作業A完了条件

| 条件 | 判定 |
|---|---|
| Springから既存Phase1処理を呼べる | 完了。実Bootコンテキストから同一クラスを生成・実行 |
| CLIとSpringで共通処理を使用 | 完了。計算/サービス層を変更・複製せずQ等で照合 |
| 既存計算・入力・CLI維持 | 完了。既存8,004件・Node・CLI wrapper成功 |
| Phase1/STEP05-1既存テスト成功 | 完了。Mavenブリッジと既存11件を継続 |
| 固定期待値一致 | 完了。Q・ALL-A/B/C・16成立/11加算/5除外・総和0 |
| 実DB非更新 | 完了。前後のハッシュ・サイズ・更新日時・関連ファイル比較一致 |
| 業務Web更新を先行公開しない | 完了。Controller/URLを追加せず未準備を維持 |
| 記録・未実施・申し送り | 完了。本書に記録 |

作業Aの範囲で終了する。作業Bへの着手は行っていない。

## 環境整理・回帰再検証（2026-12-07追記）

### E-1. 結果と範囲

**環境整理と今回の回帰確認は完了。STEP05-1・作業Aの実装は維持し、作業Bには未着手。** 過去の実装・コミットへ戻していない。配布版のDB保存先・利用管理記録・OSロック・採用ルール・スキーマは変更していない。

以前のMaven移動後の`clean verify`失敗は、実行中の`target/hanaawase-1.0.0.jar`のロックによるものだった。過去ログ`build/maven-relocation/clean-verify-online.log`を保持したまま、今回の成功結果を追加する。Mavenは既存の`.mvn/wrapper`を使用し、再取得・再移動していない。

証拠は[build/phase2-verification/environment-cleanup](build/phase2-verification/environment-cleanup)配下。今回も受け入れ条件全体の未実装部分を合格へ変更しない。

### E-2. 変更・削除ファイル

| ファイル | 区分 | 内容・理由 |
|---|---|---|
| .gitignore | 既存未コミット差分を確認して維持 | Maven本体のbin/boot/conf/lib等だけを除外。build/targetも除外。今回の追加修正は不要だった |
| README.txt | 変更 | 標準MavenとローカルMaven、新規クローンの前提、相対パスの回帰コマンド、開発用起動と一時領域を明記。無関係な履歴は維持 |
| AGENTS.md | 新規 | 既存文書がなかったため、プロジェクト内配置・生成物・外部配置の承認と例外・不明ファイル保持・環境/Git管理・終了報告の規則を追加 |
| development.ps1 | 新規 | 開発用JVMオプションを返す小さな共通関数。環境変数を変更しない |
| build.ps1 | 変更 | javac/JVMの一時領域をbuild/tmp/phase1へ、Verifyのuser.homeを専用領域へ限定 |
| run.ps1 | 変更 | 任意の`-Development`指定時だけCLIのJVM一時領域をbuild/tmp/cliへ設定。既存引数・指定なしの実行を維持 |
| run-web-dev.ps1 | 新規 | 開発用Web起動だけのJVM/Tomcat一時領域・ログを指定。通常のjava -jar設定は変更しない |
| pom.xml | 変更 | 既存resourcesプラグインでテスト一時領域を準備し、Surefireのfork JVMへjava.io.tmpdir/org.sqlite.tmpdirを渡す。依存・プラグイン版は変更なし |
| src/test/runtime/README.txt | 新規 | 初回ビルドでもbuild/tmp/junitが存在するよう、Mavenのgenerate-test-resourcesでコピーするマーカーと説明 |
| src/test/java/jp/hanaawase/persistence/PersistenceVerification.java | 変更 | 別JVMのCLI検証にも親のtmpdir・SQLite展開先・user.homeを渡す。期待値・テスト数・拒否条件は変更しない |
| phase2-step05-2-results.md | 追記 | 本記録。既存結果・過去の失敗記録を削除しない |

指定プロファイルのみ、削除前の絶対パス・workspace内であること・reparse pointがないことを確認して削除した。

- `C:\project\hanaawase\build\phase2-verification\step05-1\browser-chrome-1796611247774`
- `C:\project\hanaawase\build\phase2-verification\step05-1\browser-edge-1796611255723`

開始時CIM照会では、プロジェクトのJava/Webプロセスと両プロファイルを使うChrome/Edgeは0件。ソース・テストに固定プロファイル参照がないこと、別保存のPNG/JSON/ログがプロファイルを必要としないことを確認した。[deleted-profiles.json](build/phase2-verification/environment-cleanup/deleted-profiles.json)へ記録。既存のPNG/JSON/ログ36ファイルは[ハッシュ一覧](build/phase2-verification/environment-cleanup/preserved-browser-evidence.json)と照合し、削除後も完全一致した。

`build/manual-check.db`、`build/wrapper-init-7d0f85220b6f4efe9ade22aea5d6a999.db`は開始前後のSHA-256一致を確認して保持。その他の用途不明生成物・既存Windows一時ファイルは削除していない。削除済みの`phase2-test-case_P2-C42、第6章修正内容.png`は復元も追加操作もせず、削除経緯不明の申し送りを維持する。

### E-3. 一時生成物と通常実行の分離

| 対象 | 開発・検証時の配置 | 確認方法 |
|---|---|---|
| MavenテストのJVM一時領域 | build/tmp/junit | Surefire XMLのjava.io.tmpdirを確認 |
| テスト内Tomcat | build/tmp/junit/tomcat.*、tomcat-docbase.* | 実際の生成ディレクトリを確認。固定basedirを共有させず、複数コンテキストの分離を維持 |
| Mockito生成JAR | build/tmp/junit/mockitoboot*.jar | 生成ファイルを確認。標準のテスト機構・依存を維持 |
| MavenテストのSQLite JNI | build/tmp/junit/sqlite-* | org.sqlite.tmpdirのXML値とDLL生成先を確認 |
| Phase1独自検証・コンパイル | build/tmp/phase1 | javacの-Jオプションとjavaの-Dオプション。実際のSQLite DLLを確認 |
| 開発用CLI | build/tmp/cli | run.ps1 -Developmentでのみ指定。別プロセスの実CLI操作を確認 |
| 開発用Web | build/tmp/web、同配下tomcat | run-web-dev.ps1でのみ指定。JAR起動・HTTP応答・停止を確認 |
| 開発用Webログ | build/logs/development-server.log | 起動・HTTP初期化・graceful shutdownを保存 |
| Mavenテスト用user.home | build/phase2-verification/step05-2-A/junit-home | 既存設定を維持。XMLで確認。設定先ディレクトリは実際に書込みが必要になるまで不存在でもよい |
| Phase1 Verify用user.home | build/phase2-verification/phase1-user-home | Verify時だけ指定し、子CLIにも引継ぎ |
| ブラウザ検証 | 既存のbuild/phase2-verification内に作る設計を維持 | 今回は旧専用プロファイル2件だけ整理。正式Playwrightは未導入 |

[runtime-locations.json](build/phase2-verification/environment-cleanup/runtime-locations.json)に実測の生成先を保存。POMの一時領域は`${project.basedir}`から解決し、PC固有の絶対パスをアプリ本体/POMへ追加しない。resourcesプラグインはもともとMavenで使用しているものを再利用し、新しい依存ライブラリは追加していない。

テスト用user.homeと一時領域は別に扱う。通常の`run.ps1`（Developmentなし）と`java -jar`は従来の利用者環境を使用し、配布版データ配置の設計を上書きしない。Windows全体・ユーザー全体のPATH/TEMP/TMP、MAVEN_OPTS等は変更しない。開発用指定は起動するJVMの引数に限定する。

**標準の外部一時領域を許容するもの：** WindowsのSurefire起動用ブートファイルは、テストforkより前のMaven JVMでOS標準一時領域へ作られる。JDKのattach/性能管理等もOSの仕組みを使用し得る。これらまで変更するためのMaven全体・OS環境変数変更や、ライブラリの改造は行わない。通常実行モードのCLI/JARも標準一時領域を使用する。既存の.m2依存キャッシュ・JDK等の標準外部配置は維持する。

参照：[Surefire一時領域](https://maven.apache.org/surefire/maven-surefire-plugin/test-mojo.html#tempDir)、[SQLite JDBC展開先](https://github.com/xerial/sqlite-jdbc/blob/master/USAGE.md#configure-directory-to-extract-native-library)、[Spring BootのTomcat basedir](https://docs.spring.io/spring-boot/4.0/appendix/application-properties/index.html)。実装版についてもSurefire 3.5.6の設定動作と実際の出力先を確認した。

### E-4. Maven・Git除外・新規クローン

Maven本体は`.mvn/wrapper`のまま。正式Wrapperの`mvnw`/`mvnw.cmd`/maven-wrapper.properties等は今回追加していない。正式導入はSTEP05-6で検討する。

`git check-ignore`でローカルMaven・build/ci-m2・build/tmp・targetが除外されることを確認した。一方、将来の`mvnw.cmd`・`mvnw`・`.mvn/wrapper/maven-wrapper.properties`・`.mvn/wrapper/maven-wrapper.jar`、今回のAGENTS.md・テスト設定ファイルが除外されないことを確認した。ソース・固定fixture・正式文書をまとめて除外するルールは追加していない。

READMEは標準MavenとローカルMavenを別記し、初回はJDK/Maven等と依存取得が必要であること、ローカル本体・キャッシュ・生成物がクローンには含まれないことを明記した。Mavenの実行はプロジェクトルートからの相対パスを使用する。新規クローンや別PC・GitHub Actionsでの実行は今回未実施だが、テスト用ディレクトリはMaven自身で準備でき、Windows固有の絶対パスやPowerShellをMavenテストの前提へ追加していない。

### E-5. clean verifyの再実行結果

実コマンド（プロジェクトルート）：

```powershell
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
```

| 項目 | 実測 |
|---|---|
| Maven | Apache Maven 3.10.1、Maven homeはプロジェクト内.mvn/wrapper |
| Java | Eclipse Temurin 21.0.12.1+1-LTS |
| Spring Boot | 4.0.10、変更なし |
| Tests run | **119** |
| Failures / Errors / Skipped | **0 / 0 / 0** |
| 結果 | **BUILD SUCCESS** |
| 完了時刻 | 2026-12-07 13:59:11 JST |
| 所要時間 | 1分27秒 |
| 過去119件との差 | 件数・クラス別内訳の変更なし。環境指定と子CLI引数伝播だけを変更 |

内訳：WebConfigTest 1、WebFoundationTest 10、Phase1ConnectionTest 3、Phase1RegressionTest 3、Phase1CandidateExchangeTest 102。

Phase1RegressionTestの3件内部では、既存の62＋7,778＋164＝8,004件が実行されたことをPASS出力で確認した。JUnit119件と内部8,004件を別々の独立テストとして加算しない。

証拠：[maven-clean-verify.log](build/phase2-verification/environment-cleanup/maven-clean-verify.log)、target/surefire-reports。cleanによるtarget削除、全119件の実行、JAR再生成・repackageまで成功した。開始時のプロセス照会で対象Java/Webプロセスは0件、8080待受けなし。以前のJAR使用中によるclean失敗は今回解消した。他者のプロセス停止は行っていない。

### E-6. 回帰結果

| 対象 | 結果・範囲 | 証拠 |
|---|---|---|
| build.ps1 -Verify・既存Java | 8,004件成功。62/7,778/164の内訳を維持 | [phase1.log](build/phase2-verification/environment-cleanup/phase1.log) |
| Nodeサンプル | 48枚一致・正常4・不正12・役41成功 | [node-data.log](build/phase2-verification/environment-cleanup/node-data.log) |
| Node DB制約 | 12項目成功。実DBは読取り専用、試験更新はメモリ内 | [node-schema.log](build/phase2-verification/environment-cleanup/node-schema.log) |
| 開発用CLI | run.ps1でinit→3人登録→3回戦試合作成→Q保存→summary。得点140/-135/-5、順位1/3/2、全exit0 | [cli-regression-final.log](build/phase2-verification/environment-cleanup/cli-regression-final.log)、[cli-results.json](build/phase2-verification/environment-cleanup/cli-results.json) |
| 通常CLI | Developmentなしで既存のsummary 1引数を実行しexit0、同じQ得点を確認。従来引数を維持 | [cli-standard-summary.log](build/phase2-verification/environment-cleanup/cli-standard-summary.log) |
| Spring Boot実プロセス | run-web-dev.ps1でPID18556を起動。8080起動・S00/CSS応答後、こちらの起動セッションにCtrl+Cを送りGraceful shutdown completeを確認。停止後の8080待受けなし | [development-server.log](build/phase2-verification/environment-cleanup/development-server.log)、[listening.txt](build/phase2-verification/environment-cleanup/listening.txt) |
| S00・未準備保護 | 実JARの/startup・/startup/statusは200でDB未準備、/games GETはS00へ302、POSTは不正CSRF403、test-only URLは404 | [http-results.json](build/phase2-verification/environment-cleanup/http-results.json) |
| CSRF・HTTPセッション・共通エラー | 既存WebFoundationTest10件すべて成功。正当CSRFでも更新503、Cookie属性・別セッション、400/403/404/409/503/500等を維持 | maven-clean-verify.log |
| ループバック制限 | 実待受けは127.0.0.1:8080だけ。既存の設定上書き拒否・Host/Originテストも成功 | listening.txt、WebConfigTest、WebFoundationTest |
| 作業A接続 | 既存Spring接続3件成功。共通クラスの利用、起動時DB非生成、Q・ALL-A/B/C固定値と16成立/11加算/5除外・総和0を維持 | Phase1ConnectionTest、maven-clean-verify.log |
| 同等候補・業務未公開 | 候補計算102件成功。業務Controller追加なし。未準備保護・本番にtest-only URLがないことを確認 | Phase1CandidateExchangeTest、http-results.json |

CLI回帰の初回補助スクリプトは、PowerShellのstderr変換により既存SLF4J警告を停止扱いして終了した。アプリ本体や期待値を変更せず、補助スクリプトの出力取得を独立プロセスのstdout/stderrファイルへ変更して再実行し成功した。初回[cli-regression.log](build/phase2-verification/environment-cleanup/cli-regression.log)も保持する。SLF4J NOP、NodeのSQLite実験機能、Mockito動的agentの既存警告を隠す依存変更はしていない。

今回のS00表示確認は実JARへのHTTP・生成HTML/CSSによる確認。実Chrome/Edgeの画面撮影は再実施せず、STEP05-1の既存証拠を保持した。P2-T31等の全画面受け入れや、未実装業務条件を合格にしていない。

### E-7. DB・保持対象の非更新

| 項目 | 作業前 | 作業後 |
|---|---|---|
| 実DB SHA-256 | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |
| サイズ | 102400 bytes | 102400 bytes |
| 最終更新UTC | 2026-11-26T07:29:41.1323964Z | 同一 |
| journal/wal/shm | 全て不存在 | 全て不存在 |

[db-before.json](build/phase2-verification/environment-cleanup/db-before.json)と[db-after.json](build/phase2-verification/environment-cleanup/db-after.json)が一致。用途不明DB2件と旧ブラウザ証拠36件もハッシュ一致。検証の書込みはbuild内の専用DBだけに限定した。

### E-8. 未解決事項と作業Bへの申し送り

- 今回の実施範囲に未解決の不合格なし。新規クローン・他PC・GitHub Actions・実ブラウザ再撮影・全機能オフラインは今回未実施。
- Surefire起動用等の標準OS一時領域は前述の理由で許容する。Maven本体や他アプリの環境変数を変更して完全隔離する方式は採用しない。
- 正式Wrapper・Playwright・配布JAR資源・オフライン・CI整備はSTEP05-6で検討・検証する。
- 用途不明DBと既存Windows一時ファイルは保持した。削除済みPNGの経緯不明を引き継ぐ。今回は復元・追加削除なし。
- **作業Bへ進むための環境上の阻害は今回の回帰では認められない。ただし今回は未着手で、別途の作業指示を待つ。** 単一所有・30分・NEW/EDIT・トークン・revision/世代・OperationStore等は未実装・未合格のまま。

以上の環境整理・回帰結果の報告をもって今回の作業を終了する。
