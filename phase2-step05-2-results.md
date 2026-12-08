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

## 作業B：共通更新制御・操作セッション（2026-12-07）

### B-1. 目的・参照資料・開始状態

今回の判定は**作業Bの基盤実装完了**。作業C・D、STEP05-3以降および業務画面の公開は実施していない。上記の「作業B未着手」は、その記録時点の状態として保持する。P2-T53・T54・T63・T64等の受け入れ条件全体は、今回の基盤テスト成功によって合格にしない。

参照：`AGENTS.md`、`phase1-requirements.md`、`phase1-functional-spec.md`、`scoring-design.md`、`test-cases.md`、`phase1-guide.md`、DB設計・SQL、`phase2-requirements.md`、`phase2-screen-design.md`、`phase2-design.md`（特に6.1.1・6.1.2・9.1）、`phase2-test-cases.md`（4.53・4.54・4.63・4.64）、`phase2-step05-1-results.md`、本書の作業A・環境整理の記録。

- 開始コミット：`97ad7418e893c228cbfd994c7e40d289daf5b134`（phase2_Step05-2A_2）。開始時の作業ツリーは変更なし。commit・push・reset等は行っていない。
- 変更前Maven：119件、Failures / Errors / Skipped = 0 / 0 / 0、BUILD SUCCESS。
- 変更前`build.ps1 -Verify`：計算62・入力契約7,778・永続化164、計8,004件成功。
- 証拠：[baseline-maven.log](build/phase2-verification/step05-2-B/baseline-maven.log)、[baseline-phase1.log](build/phase2-verification/step05-2-B/baseline-phase1.log)。
- 実行環境：Java Temurin 21.0.12.1+1-LTS、Apache Maven 3.10.1、Spring Boot 4.0.10、SQLite JDBC 3.50.3.0。バージョン・依存関係・Maven配置・PATHに変更なし。[versions.log](build/phase2-verification/step05-2-B/versions.log)

### B-2. 共通更新制御と読取りの構成

`web.application.UpdateCoordinator`をアプリ全体で1つのsingleton Beanとして登録した。設計どおり`ReentrantLock.tryLock()`を使い、取得できない要求は409で即時拒否する。待ち行列・非同期実行・後日の自動実行は設けない。同一スレッド内で再入しようとする呼出しも拒否する。取得した実行スレッドが`finally`で解放する。

| 入口 | 責務 | 時刻・改訂への影響 |
|---|---|---|
| `start` | 空き・期限・停止状態を検証し、操作所有者を取得 | 取得時刻とlastUsedAtを設定。全体世代を進める |
| `post` | 所有・期限・bootId・世代・個別revision・追加の受付条件を共通ロック内で検証し、同期処理を実行 | 受理時に世代・対象revisionを進め、正常に終了した処理は終了時刻を反映 |
| `prepare` | フォーム等の新規発行に必要な処理を直列化する接続口 | 通常POSTと区別。世代・既存revision・lastUsedAtを進めない。期限切れの整理もしない |
| `end` | 所有・期限・世代と終了ガードを検証して資源を整理し、所有を終了 | 世代を進める。HTTPセッションをinvalidateしない |
| `view` | AtomicReferenceから不変のUpdateViewを取得する純粋な参照 | ロック待ち・発行・期限整理・期限延長・業務状態変更なし |

共通ロックは処理の受付から終了・反映まで保持する契約とした。将来のDB処理をコールバックへ接続する際は、トランザクションと接続の終了、操作記録の確定、不変の業務表示の公開まで終了させてから戻る必要がある。今回DB更新処理は接続していない。

`UpdateView`は世代、所有区分、処理中・更新停止中、所有者向け時刻だけを一体公開する。HTTPセッションID・内部lease ID・変更中の入力本体は公開しない。他所有者向けには取得時刻・lastUsedAtも公開しない。個別画面の読取り権限やDBの読取り専用処理は後続工程で接続する。

### B-3. 操作セッションと期限

`OperationSession`はHTTPセッションIDに結び付く不変のメモリ内leaseで、アプリ全体に最大1件。`Caller`はサーバーの`HttpSession`からのみ作成し、本文のowner等を所有権判定に使わない。同じCookieを持つタブは同一所有者になる。別HTTPセッションからの取得・更新は拒否する。HTTPセッションの消失やブラウザ終了を、実行中処理の解放根拠にしない。

設計6.1.2に従い`server.servlet.session.timeout=0`を設定した。実Tomcat上で`getMaxInactiveInterval() <= 0`を確認した。CookieのHttpOnly・SameSite=Lax、CSRF等の既存設定は維持した。HTTPセッションのアクセス時刻と業務上のlastUsedAtは同期させない。

| 条件 | 今回の動作・検証 |
|---|---|
| 取得時 | 注入されたClockの時刻を取得時刻・lastUsedAtへ設定 |
| 正当な通常POST | SUCCESS / INPUT_INVALID / ROLLBACK_CONFIRMEDという「処理終了を確認した」通知を受け、ロック解放前の終了時刻で更新 |
| GET・状況照会・表示準備・未送信入力 | 通常POSTの終了処理を通さず、期限を延長しない |
| 古いフォーム・世代、別所有者、追加受付検証の拒否 | 受理前に拒否し、世代・revision・lastUsedAtを変えない（通常の期限切れ整理は別） |
| CSRF不正 | 既存Spring Securityで入口到達前に403。期限・世代を変えない |
| 29分59.999秒 | 受付可能 |
| 30分ちょうど・30分超 | 受付前に失効。期限切れPOST自身による延長を許さない |
| 期限切れの純粋な参照・表示準備 | 参照では期限切れと表示可能。表示準備は拒否するが整理しない |
| 安全な更新入口での通常失効 | 共通ロック内で資源整理契約を呼び、所有を解放する。DBは変更しない |
| 31分かかる正常処理 | 実行中のロック・所有を保持し、強制中断しない。終了時刻でlastUsedAtを更新 |
| 結果不明・復旧必要 | 更新停止を保持。時間経過やHTTPセッション消失で通常復帰・所有移譲しない |

入力エラー・rollback確認済みの通知は、DB結果を検出する実装ではない。未分類の実行例外をrollback済みと推測せず、更新停止へ移行する。`requireRecovery()`は後続処理が停止を通知する最小限の接続口であり、停止後に通常成功として返さない。UNKNOWNの識別、commit／rollback確認、OperationStore、復旧処理の本実装は作業D以降に残す。

### B-4. revision・世代と作業Cへの接続契約

- 起動ごとにbootIdを生成し、全体generationをメモリ内で管理する。
- `Revision`は個別資源用のサーバー内ハンドル。Coordinatorと取得したleaseに結び付け、旧leaseや別Coordinatorでの再利用を拒否する。setupId・draftId等の具体的な資源識別は作業Cで結び付ける。
- `Version(bootId, generation, revision)`の3項目を別々に照合する。全体世代だけで個別revision検証を代用しない。
- 受理済み通常更新では世代・対象revisionを進める。入力エラー・確認済みrollbackで業務入力を保持する場合にも、進めた値を巻き戻さない。受付拒否では進めない。
- 受付後の追加実行を許可するには、呼出し側が明示的に最新状態を再取得する。古い要求の統合・再実行を行わない。
- `AdmissionCheck`は、作業Cのトークン・段階等の読取り専用受付検証をロック内へ接続するための契約。拒否は業務変更前に行う。
- `SessionResources.checkEndAllowed()` / `clear(EXPLICIT|EXPIRED)`は作業Cの終了ガード・メモリ内資源整理の契約。現在は資源が存在しないためNONEを使う。テストでは終了拒否、通常失効、整理失敗を差し込んだ。NEW・EDITやD04の実装はない。
- コールバックの能力オブジェクトは呼出し元スレッド・実行期間内だけで使用可能。終了後や別スレッドでの改訂操作を拒否する。

### B-5. 変更ファイル一覧

| 区分 | ファイル | 変更理由 |
|---|---|---|
| 追加 | `src/main/java/jp/hanaawase/web/application/UpdateCoordinator.java` | 全更新の非待機排他、所有・期限・改訂の受付、停止、表示準備と読取りの区別 |
| 追加 | `src/main/java/jp/hanaawase/web/application/OperationSession.java` | HTTPセッションに結び付く不変の操作lease・利用時刻 |
| 追加 | `src/main/java/jp/hanaawase/web/application/UpdateView.java` | 途中の入力を露出しない不変の運用状態表示 |
| 追加 | `src/main/java/jp/hanaawase/web/application/UpdateRejectedException.java` | 安全な固定文言と409の共通受付拒否 |
| 追加 | `src/main/java/jp/hanaawase/web/application/SessionResources.java` | 後続の終了ガード・期限整理の接続契約 |
| 変更 | `src/main/java/jp/hanaawase/web/config/WebConfig.java` | Clockとsingleton CoordinatorをDI登録。既存Phase1 Beanを維持 |
| 変更 | `src/main/resources/application.properties` | 設計指定のHTTPセッション無操作自動失効の無効化 |
| 追加 | `src/test/java/jp/hanaawase/web/application/UpdateCoordinatorTest.java` | 制御可能なClock・ラッチによる31件の基盤検証 |
| 追加 | `src/test/java/jp/hanaawase/web/OperationSessionHttpTest.java` | テスト専用HTTPアダプターでCookie・CSRF・所有・改訂等を確認する1件の複合シナリオ |
| 変更 | `phase2-step05-2-results.md` | 本章を追記。過去の成功・失敗記録を保持 |

アプリのController・テンプレート・CSS・Phase1コード・固定fixture・pom.xml・GitHub Actions・README・.gitignore・AGENTS.mdは変更していない。ソース／設定／文書の削除なし。Maven cleanによるtargetの再生成以外に既存生成物を削除していない。用途不明DB・削除済みPNGにも手を加えていない。

証拠・CLI用DB・補助スクリプトはGit除外済み`build/phase2-verification/step05-2-B/`へ作成した。既存の一時領域設定（`build/tmp/junit`、`build/tmp/phase1`、`build/tmp/cli`、`build/tmp/web`、Mavenキャッシュ`build/ci-m2`、テスト用home `build/phase2-verification/step05-2-A/junit-home`）を使用する。通常CLI・Maven起動補助等の標準一時領域は前章の許容範囲を維持。プロジェクト外の新しいアプリ固有ファイル作成や全体環境変数変更は行っていない。

### B-6. 実行コマンド・最終結果

プロジェクトルートをカレントディレクトリとしたPowerShellで実行する。ローカルMaven本体は正式なWrapperではなく、新規クローンには含まれない。標準Maven環境なら先頭の実行ファイルを`mvn`へ置き換える。今回は取得済みキャッシュでオフライン実行できた。

```powershell
& .\.mvn\wrapper\bin\mvn.cmd -v
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' verify
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=UpdateCoordinatorTest' test
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=UpdateCoordinatorTest,OperationSessionHttpTest' test
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
& .\build\phase2-verification\step05-1\tools\node.exe samples/verify-data.mjs
& .\build\phase2-verification\step05-1\tools\node.exe db/verify-schema.mjs
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build\phase2-verification\step05-2-B\cli-regression.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run-web-dev.ps1
```

基準verifyは変更前、対象指定テストは実装途中、clean verifyは実装途中150件と最終151件の2回を実行した。初回の対象指定テストは非static内部クラスPreparationのimport不足でコンパイル失敗し、明示import追加で修正した。[coordinator-test.log](build/phase2-verification/step05-2-B/coordinator-test.log)を保持する。その後の対象指定30件成功、全体150件成功も保持し、フォーム発行中の排他・読取り検証追加後の151件を最終結果とする。既存テストの削除・無効化・期待値変更は行っていない。

| 最終Maven内訳 | Tests run | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| UpdateCoordinatorTest（新規） | 31 | 0 | 0 | 0 |
| OperationSessionHttpTest（新規） | 1 | 0 | 0 | 0 |
| WebConfigTest（既存） | 1 | 0 | 0 | 0 |
| WebFoundationTest（既存） | 10 | 0 | 0 | 0 |
| Phase1ConnectionTest（既存） | 3 | 0 | 0 | 0 |
| Phase1RegressionTest（既存） | 3 | 0 | 0 | 0 |
| Phase1CandidateExchangeTest（既存） | 102 | 0 | 0 | 0 |
| **合計** | **151** | **0** | **0** | **0** |

**BUILD SUCCESS**、2026-12-07 15:07:48 JST完了、所要1分25秒。従来119件に32件追加した。Phase1RegressionTest内部の8,004項目は別のJUnit件数として二重加算しない。clean・JAR再生成・repackageまで成功し、JAR使用中エラーなし。[maven-clean-verify-final.log](build/phase2-verification/step05-2-B/maven-clean-verify-final.log)、[test-summary.json](build/phase2-verification/step05-2-B/test-summary.json)、`target/surefire-reports/`。

| 回帰対象 | 結果・証拠 |
|---|---|
| Phase1 Java / build.ps1 -Verify | 62 + 7,778 + 164 = 8,004項目成功。[phase1-regression.log](build/phase2-verification/step05-2-B/phase1-regression.log) |
| Nodeデータ | 札48件、正常4、不正12、役fixture41成功。[node-data.log](build/phase2-verification/step05-2-B/node-data.log) |
| Nodeスキーマ | 12項目成功。実DBはreadOnly、更新検証はメモリ内。[node-schema.log](build/phase2-verification/step05-2-B/node-schema.log) |
| 既存CLI | 専用DBでinit→3人物→試合開始→Q保存→summary、全exit0。得点140/-135/-5、順位1/3/2。Developmentなしの通常run.ps1 summaryでも同じ結果。[cli-regression.log](build/phase2-verification/step05-2-B/cli-regression.log)、[cli-results.json](build/phase2-verification/step05-2-B/cli-results.json)、[cli-standard-result.log](build/phase2-verification/step05-2-B/cli-standard-result.log) |
| 作業Aの接続 | 共通RoundCalculator・GameService、起動時DB非生成、Q・ALL-A/B/C・同等候補102件を維持。Mavenの既存接続／回帰テストで確認 |
| STEP05-1 | 既存10件成功。CSRF、Cookie、400/403/404/409/503/500の安全な共通表示、未知URL、Host/Origin、未準備保護を維持 |

Qは札点88/83/93・役点90/0/40・得点140/-135/-5。ALL-Aは264/0/0・470/0/0・1116/-558/-558、ALL-Bは0/264/0・0/470/0・-558/1116/-558、ALL-Cは0/0/264・0/0/470・-558/-558/1116。全16役成立・11加算・5除外、総得点0を既存接続テストで再確認した。Phase1の人工配分計算テストと月別0・2・4枚を満たす接続用fixtureは区別したまま。Web入力画面・正常入力フローの受け入れ確認は未実施。

Mockito自己attach・Byte Buddy agent・Node SQLite実験機能・CLI SLF4J等の既存警告は保持した。PowerShellのログ取込みで警告がNativeCommandError表記になる場合もあるが、上記の終了コード・JUnit XML・PASS出力で結果を確認した。警告を隠すための依存変更はしていない。

### B-7. 設計ケースとの対応・排他／期限の検証

| ケースID | 今回の基盤結果 | 受け入れケース全体の判定・残件 |
|---|---|---|
| P2-C53-01 | 個別revision・全体世代・bootIdの旧要求409、拒否時に最新値／lastUsedAtを保持 | 部分検証。札・担当・保存・修正・削除・破棄の実機能は未実施 |
| P2-C53-02 | ラッチで先行要求を保持し、同revision後続が解放前に409。先行終了後も後続実行0、旧要求は再送しても409 | 基盤成功。実draftによる検証は作業C以降 |
| P2-C53-03 | 旧leaseの改訂ハンドル再利用拒否のみ確認 | 未実装。破棄済みdraft・直近COMMITTED再送はC・D |
| P2-C54-01 | 同一ロック内でrevision・世代を独立照合 | 部分検証。setupId・S01選択・二重試合の実検証は未実施 |
| P2-C54-02 | 入力エラー／rollback確認通知で終了時刻反映、進めた改訂を保持、受付拒否では進めない | 部分検証。NEW保持・D04・実トランザクション・保存済み結果案内はC・D |
| P2-C54-03 | 別所有・同時要求の拒否を確認 | 部分検証。試合／NEW作成のDB連携は未実施 |
| P2-C63-01 | post/start/end/prepareと期限整理が同一tryLock。即時拒否・最大1件・自動実行0・再入拒否・例外時解放 | 基盤成功。全業務入口一覧への適用は後続工程 |
| P2-C63-02 | 実行中にも不変UpdateView参照可能。過去スナップショット不変、他所有者に時刻非公開、入力本体を公開しない | 基盤成功。履歴／成績のDB読取りと業務Viewは未実施 |
| P2-C63-03 | フォーム表示準備中も共通排他、競合時発行0、純粋な参照は可能。表示準備で期限・世代を進めない | 基盤成功。実フォーム再利用・操作トークン発行はC |
| P2-C64-01 | 同じHttpSession／Cookieの共有、別セッション取得・更新拒否、偽owner本文でも所有移譲なし、同時取得1件 | 基盤成功。S01操作UIは未実施 |
| P2-C64-02 | 制御可能Clockで正常・入力エラー・rollback確認通知の全3分岐を処理開始10分／終了12分として検証 | 基盤成功。実業務・実DBの各分岐は後続 |
| P2-C64-03 | 29:59.999受付、30:00.000／30:00.001／31分拒否。GET・発行準備・旧フォーム・別所有・CSRFで期限延長0。GETで整理しない | 基盤成功。画像／画面入力／実操作トークンを伴う全フローは未実施 |
| P2-C64-04 | ラッチ中にClockを31分へ進めても処理／所有を保持、終了時刻反映。例外・停止通知後は90分／120分経過でも停止維持。HTTPセッションinvalidate後も解放しない | 基盤成功。UNKNOWNのDB結果判定と実OperationStore連携はD |
| P2-C64-05 | 終了ガード拒否で資源保持、承認可能時に整理、期限整理は同じロック内、整理失敗なら停止・所有移譲なし | 接続契約のみ検証。NEW・EDIT・奇数保留・D04実処理とOSロックは未実施 |

同時実行テストはCountDownLatchで先行処理の実行点を固定し、後続Futureが先行ラッチ解放前に完了することを検証した。sleepの時間差で競合を作っていない。Future／ラッチのタイムアウトはハングを不合格にする上限としてのみ使う。31分処理と境界値はClockの時刻を進め、実時間の待機は行わない。

**P2-T53・T54・T63・T64全体は未合格（部分検証）**。P2-T31等の全画面確認およびP2-T65の操作トークン全体も未合格のまま。

### B-8. 実JAR・HTTP・終了確認

最終JARを既存`run-web-dev.ps1`で検証用に起動した（PID336）。接続先は`http://127.0.0.1:8080/startup`。netstatで**127.0.0.1:8080のみ**のLISTENINGを確認した。

| HTTP確認 | 結果 |
|---|---|
| GET /startup・/startup/status | 200、S00・DB未準備を表示、READY表記なし |
| GET /css/common.css | 200 |
| GET /games | 302でS00へ戻る |
| GET /__test-control/bootstrap・/__test/form・未知URL | 404。テスト用ControllerはJARに含まれない |
| CSRFなしPOST /games・/session/start | 403 |
| 正当CSRF付きの業務POST | 既存WebFoundationTestと新規HTTPテストで503を維持。業務用ハンドラーを公開していない |
| 停止 | この検証セッションへCtrl+Cを送信。Graceful shutdown completeを確認し、8080待受け消失を確認 |

Ctrl+CによるPowerShell実行セッションの終了コードは1だったが、Springのgraceful shutdownログと待受け消失を確認している。他のプロセスは停止していない。

証拠：[http-results.json](build/phase2-verification/step05-2-B/http-results.json)、[listening.txt](build/phase2-verification/step05-2-B/listening.txt)、[development-server.log](build/phase2-verification/step05-2-B/development-server.log)、[shutdown-result.txt](build/phase2-verification/step05-2-B/shutdown-result.txt)、[jar-classes.txt](build/phase2-verification/step05-2-B/jar-classes.txt)。今回の表示確認は実HTTPとHTML/CSSによるもの。実ブラウザの再撮影・全viewport確認は未実施で、STEP05-1の証拠を保持する。

### B-9. 実データDBの非更新

| 項目 | 作業前 | 作業後 |
|---|---|---|
| db/hanafuda_cards.db SHA-256 | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |
| サイズ | 102400 bytes | 102400 bytes |
| 更新時刻UTC | 2026-11-26T07:29:41.1323964Z | 同一 |
| journal / wal / shm | 全て不存在 | 全て不存在 |

共有読取りFileStreamによるSHA計算と関連ファイルの存在確認だけでスナップショットを取得した。[db-before.json](build/phase2-verification/step05-2-B/db-before.json)と[db-after.json](build/phase2-verification/step05-2-B/db-after.json)は一致し、提示された既存記録値とも一致する。DBスキーマ・user_version・48枚マスタの変更なし。テスト更新は専用DB／メモリ内に限定した。

### B-10. 未実施事項・作業Cへの申し送り・最終判定

1. 作業Cでsetup/draftのID・個別Revisionハンドルを保持し、全ての状態更新を共通Coordinator内へ接続する。NEW・EDIT枠、D04、段階、操作トークン発行・失効の具体処理は未実装。
2. `SessionResources`を実資源に接続する。明示終了のEDIT／D04ガード、通常失効時のNEW／EDIT・旧フォーム・未受付トークンの整理を実装する。受付済み操作記録は未実行に戻さない。現在のNONEだけで実資源が整理されると解釈しない。
3. 本文ownerからCallerを生成しない。CSRFはSpring Securityで検証し、操作トークンとは別に扱う。トークン・資源ID・改訂・段階等の検証を共通ロック内で行い、業務入力検証は正当POST受理後の終了処理へ接続する。
4. `CompletionKind`は処理が終了したという通知契約だけ。実DBのcommit／rollback確認、接続終了、OperationStore・UNKNOWN・コミット後反映失敗・直近結果再送は作業Dで接続する。例外をrollback済みと推測しない。今回の停止状態は再起動以外で解除するAPIを持たない。
5. 各業務Viewは不変の一体スナップショットを作り、処理・記録・入力反映終了前の可変状態を公開しない。現在のUpdateViewは運用メタデータだけで、業務結果ID・戻り先・照会ID等はD以降で追加する。
6. DB準備／ReadinessGuard／Lifecycle／OSロック／利用管理記録／バックアップ／配布・CIの本整備は対象外。既存の未準備保護を解除しない。
7. 実ブラウザ・新規クローン・他PC・GitHub Actions実行は今回未実施。削除済みPNGの経緯不明、用途不明の生成物保持、正式Maven WrapperをSTEP05-6で検討する申し送りを継続する。

作業Bの完了条件（単一受付・即時拒否・所有者・30分境界・長時間処理・改訂／世代・Clock／ラッチ検証・既存回帰・DB非更新）はすべて基盤範囲で確認した。発見したコンパイル不備は修正済みで、実装方針を保留する新たな設計矛盾や未解決のテスト不合格はない。**作業Bは完了。受け入れ条件全体は部分検証のまま。作業Cには着手していない。**

## 作業C：NEW・EDIT・フォーム・操作トークン管理（2026-12-07）

### C-1. 範囲・参照・開始状態

**作業Cの基盤実装は完了。作業Dは未着手。** NEW／EDIT枠、フォームの識別・改訂、未受付トークンの発行・受付・失効を作業Bの共通制御へ接続した。業務画面・DB更新・OperationStore・DB結果の最終管理を実装していない。以下の成功は共通基盤の検証であり、P2-T30・T50～54・T63～67・T76等の受け入れ条件全体の合格ではない。

参照資料：`AGENTS.md`、`phase2-requirements.md`、`phase2-screen-design.md`、`phase2-design.md`（5.2～6.1.2、9.1～9.3）、`phase2-test-cases.md`（4.30、4.50～54、4.63～67、4.76）、`phase2-step05-1-results.md`、本書の作業A・Bと環境整理の記録。既存のPhase1モデル・CLI・テスト・DB設計との責務分担も確認した。

- 開始コミット：`4e9bd5754053d10f1c098ce18d5fcebd73e6de1b`（phase2_Step05-2B）。開始時の作業ツリーは変更なし。
- 変更前Maven verify：151件、Failures / Errors / Skipped = 0 / 0 / 0、BUILD SUCCESS。[baseline-maven.log](build/phase2-verification/step05-2-C/baseline-maven.log)
- 実行環境はJava Temurin 21.0.12.1+1-LTS、Maven 3.10.1、Spring Boot 4.0.10、SQLite JDBC 3.50.3.0を維持。[versions.log](build/phase2-verification/step05-2-C/versions.log)

### C-2. 共通管理構成

`RoundDraftService`が`DraftStore`・`FormStore`・`OperationTokens`をまとめ、同じsingleton `UpdateCoordinator`を利用する。Springへ公開するCoordinator Beanは、このサービスが使用するものと同一インスタンスである。別の更新ロック、タイマー、待ち行列は追加していない。

| 構成 | 責務 |
|---|---|
| DraftStore | アプリ全体のNEW最大1・EDIT最大1。作成・置換・入力保持・破棄・取消・起点の保護 |
| FormStore | setup／draft／確認フォームのサーバー側ID、改訂ハンドル、対象、許可操作。未知IDを取得時に作成しない |
| InputModels | 不変の入力、対象、起点、基準指紋、許可済み画面へのreturnContext等の保持契約 |
| OperationTokens | 現在有効なフォームに必要な未受付トークンのホワイトリスト。受付済み結果の履歴を持たない |
| RoundDraftService | 所有者・フォーム・許可操作・対象・トークンの受付接続、資源の一括整理、不変の入力表示の一体公開 |
| UpdateCoordinatorの接続拡張 | ロック取得後の資源ID解決、受付前の追加検証、受付中の対象確認、終了後の資源公開、公開完了後のlastUsedAt反映 |

入力用Storeの更新には有効期間内のAcceptedUpdateが必要で、別Coordinator・別スレッド・終了後の能力オブジェクトを使えない。フォーム初期生成・トークン発行は`prepare`を通す。純粋な`view`は状態を更新せず、フォーム発行・期限整理・期限延長をしない。

入力の読取りは、NEW・EDIT・setup・未受付照会情報をまとめた不変スナップショットだけを参照する。実行中の可変Entryは公開しない。CoordinatorのPublishedへ入力スナップショットも含め、運用メタデータと入力を同じAtomicReferenceの1回の取得から読む。内部leaseにも結び付け、所有者切替時に別所有者の入力・照会IDを返さない。実行中・復旧必要時には過去スナップショットの未受付一覧を表示対象から外し、「未受付だった」という古い表示を再実行の根拠にさせない。

### C-3. draftの保持・切替・破棄契約

| 条件 | 基盤の動作 |
|---|---|
| 保持枠 | NEW0＋EDIT0、NEW1＋EDIT0、NEW0＋EDIT1、NEW1＋EDIT1を許可。第2NEW・第2EDIT・入れ子EDITは拒否 |
| NEW切替 | 現在NEWのID／revisionと現在フォームを検証。取消なら準備処理を呼ばず保持。準備は旧NEWを保持したまま行い、成功後の代入だけで枠を置換 |
| 同一対象NEW | 切替先が同じ有効NEWなら既存IDを返し、複製・初期化しない。単純な第2枠作成は拒否する |
| 準備失敗 | 代入前なので旧NEWの入力・確認・基準・戻り先を保持。既知の準備失敗は呼出し側がDB開始前と確認してINPUT_INVALID等へ分類する。未分類例外をrollback済みと推測しない |
| DBを伴う置換 | 検証、必要なDB処理・成否確認、記録確定、新NEW準備の成功後にだけ置換する接続契約。実際の順序接続は作業D |
| EDIT開始 | 対象試合・回戦を固定し、存在するNEWのID／revision・baseSnapshotを起点として同じロック内で捕捉。別所有やbodyのmode等で起点を迂回しない |
| EDIT中 | EDIT自身の入力・保存用受付・取消以外の更新を共通受付で拒否。NEWの更新・確定・破棄・終了、新規入力・別編集・再開・代打・削除等を許可しない。純粋な参照は可能 |
| EDIT取消 | EDIT枠だけ解放。NEWの入力・基準・戻り先・確認状態へEDITの内容をコピーしない |
| 入力保持 | 札の順序・重複・奇数枚の保留選択もそのまま保持し、Set化・補正・同等札への置換をしない。月別検証やA変更時のB調整は未実装 |
| 基準・戻り先 | 通常の入力保持ではbaseSnapshot・returnContextを変更しない。基準はSHA-256指紋の不変値、戻り先はScreen列挙値等のサーバー保持情報。GETでDB基準を取り直さない |
| 通常失効 | 操作セッションの30分境界に従い、安全な更新入口でNEW・EDIT・setup・確認フォーム・未受付トークンを一括整理。GETでは整理しない |
| 操作終了 | NEWがあれば現在NEWフォームと承認に結び付けた入口で破棄と終了を一体実行。取消は入力を保持。既存の直接endでは未保存入力を迂回できない。EDIT中は取消／完了を要求 |
| IN_PROGRESS・復旧必要 | 処理中のロックを期限で奪わない。31分の正常処理は終了時刻で延長。停止通知後は通常破棄・終了・所有切替・期限整理で保護を解除しない |
| 旧draft・再起動 | 破棄済みIDを再登録しない。起動ごとにメモリ状態とbootIdを新しくし、未確定入力・旧フォーム・旧トークンを復元しない |

受理済みの取消・確定した失敗でも、進めた全体世代・対象revisionを巻き戻さない。入力が変わっていない場合は、保持可能なconfirmedRevisionを新revisionへ対応付ける。業務入力の保持と改訂値の進行を区別する。入力変更時の確認無効化・A/B/Cの段階判定そのものは担当する後続業務サービスの責務である。

### C-4. フォーム・操作トークンの契約

- setupId・draftId・確認フォームIDはサーバー側で発行し、対象、フォーム種別、許可操作、現在の操作lease、個別改訂ハンドルへ結び付ける。更新受付時にIDを共通ロック内で解決し、bootId・世代・revisionを照合する。本文のownerを所有権判定に使わない。
- setupの選択順0～3件・回戦数3/6/9/12はメモリ状態として保持する。人物管理・試合開始等の処理は実装していない。確認フォームは同一操作・対象の既存発行を再利用し、別更新によって不要になった確認フォームを整理する。
- トークンはSecureRandomの32バイト値から発行する。照会IDは別のUUID。トークン本体をURLへ載せず、Issued／ReceiptのtoStringも秘匿する。今回本番用フォーム・照会URLは追加していない。
- トークンは所有lease・操作種別・対象・formId・bootId・世代・revisionに結び付く。現在フォームの同一操作・対象への再発行要求は同じ未受付トークンを再利用する。
- 設計9.1に従いDB更新種別では操作トークンを必須とする。メモリだけの操作も共通排他・フォーム検証の対象とし、トークン付きで行う場合は同じ検証を通す。CSRFは独立したSpring Securityの検証である。
- 欠落・未知・別所有・別対象・別種別・別フォーム・旧改訂／世代・失効済みを拒否する。未知トークンを登録して救済しない。受付時に未受付集合から取り除き、以後の同一／異内容再利用を拒否する。入力エラー・rollback確認済みでも消費済みを戻さない。
- 受付時のReceiptはトークンの結び付き・照会ID・サーバーで生成した要求指紋だけを渡す。要求の正規化済みバイト列からSHA-256を算出し、生の要求内容・取り札・baseSnapshotをReceiptへ保存しない。具体的な業務要求の正規化は担当するMapperが行い、クライアントの指紋を信用しない。
- 未受付照会は読取りだけで、新規トークン発行・再試行許可を行わない。明示cancel-unacceptedは共通ロック内で現在未受付と確認して除去し、世代・関連改訂を進める。失効後の遅着要求を拒否する。
- 旧要求が先に受付した場合、競合する失効要求は処理中として拒否し、終了後も旧トークンを復活させない。失効が先なら旧要求を受け付けない。

現在のRegistryは未受付集合だけを保持する。**同一COMMITTEDの再送結果案内、異内容の受付済み記録との詳細照合、実行中1件／直近終了1件の保持は未実装**。Cでは消費済み再送を409として再実行させない。作業DでReceiptを使い、draftの存在・revision検査より前に直近COMMITTEDの同一要求を照合する受付順序を接続する。記録の欠落や照会情報の不在を未実行の証拠にしない。

### C-5. 変更ファイル一覧

| 区分 | ファイル | 変更理由 |
|---|---|---|
| 追加 | `src/main/java/jp/hanaawase/web/application/InputModels.java` | 不変の入力・基準指紋・戻り先・起点・setup等の共通保持契約 |
| 追加 | `src/main/java/jp/hanaawase/web/application/DraftStore.java` | NEW／EDIT単一枠、置換・取消・凍結・期限整理 |
| 追加 | `src/main/java/jp/hanaawase/web/application/FormStore.java` | サーバー側のsetup／draft／確認フォームの識別・改訂・許可操作 |
| 追加 | `src/main/java/jp/hanaawase/web/application/OperationTokens.java` | 未受付トークンの発行再利用・検証・一回受付・失効・最小Receipt |
| 追加 | `src/main/java/jp/hanaawase/web/application/RoundDraftService.java` | 共通Coordinatorへの受付接続と入力資源の一体公開・整理 |
| 変更 | `src/main/java/jp/hanaawase/web/application/UpdateCoordinator.java` | ロック内のID解決、対象capability確認、資源公開後の時刻更新、原子的終了の接続 |
| 変更 | `src/main/java/jp/hanaawase/web/application/SessionResources.java` | 一体公開の終了フックを追加。既存実装用defaultを維持 |
| 変更 | `src/main/java/jp/hanaawase/web/application/UpdateRejectedException.java` | 枠競合・EDIT凍結・未承認・不正トークンの安全な409理由 |
| 変更 | `src/main/java/jp/hanaawase/web/config/WebConfig.java` | 入力サービスと、その内部の同じCoordinatorをDI登録 |
| 追加 | `src/test/java/jp/hanaawase/web/application/RoundDraftServiceTest.java` | Clock・ラッチによる48件の枠／フォーム／トークン基盤検証 |
| 追加 | `src/test/java/jp/hanaawase/web/InputTokenHttpTest.java` | テスト専用HTTP入口でCSRFと操作トークンの独立検証・DI同一性を確認する1件の複合シナリオ |
| 変更 | `phase2-step05-2-results.md` | 本章を追記し、過去の記録を保持 |

既存テストの内容・期待値・fixtureは変更していない。Phase1コード・pom.xml・application.properties・本番Controller／テンプレート／CSS・GitHub Actions・README／.gitignore／AGENTS.mdも変更していない。ソース・文書の削除なし。Gitのcommit・push・reset等は実行していない。

実行ログ・HTML・集計JSON・CLI用専用DB・CLI補助スクリプトはGit除外済み`build/phase2-verification/step05-2-C/`へ生成した。Maven成果物は`target/`、一時領域・キャッシュ・テスト用homeは前章の既存設定を維持。新しいアプリ固有ファイルをプロジェクト外へ配置していない。

### C-6. テスト結果・コマンド

プロジェクトルートのPowerShellで実行。ローカルMavenは正式なWrapperではなく、標準Mavenを使う環境では先頭を`mvn`へ置き換える。

```powershell
& .\.mvn\wrapper\bin\mvn.cmd -v
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' verify
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-DskipTests' package
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=UpdateCoordinatorTest,RoundDraftServiceTest' test
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=UpdateCoordinatorTest,RoundDraftServiceTest,InputTokenHttpTest,OperationSessionHttpTest' test
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
& .\build\phase2-verification\step05-1\tools\node.exe samples/verify-data.mjs
& .\build\phase2-verification\step05-1\tools\node.exe db/verify-schema.mjs
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build\phase2-verification\step05-2-C\cli-regression.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run-web-dev.ps1
```

初期コンパイル確認の`-DskipTests package`はテスト未実施として扱い、検証合格の根拠にしない。続く対象指定テストの初回は新規テストの非static内部型import不足とAssertJ型推論でコンパイル失敗、修正後の76件では1件の新規テスト前提が第2NEW拒否に抵触した。フォーム生成順を正しい前提へ修正し、基盤80件成功、全件199件成功を確認した。その後の読取り公開の補強と回帰テスト1件追加を経て、最終200件成功を確認した。初期失敗・中間結果も保持する：[compile.log](build/phase2-verification/step05-2-C/compile.log)、[input-tests.log](build/phase2-verification/step05-2-C/input-tests.log)、[input-tests-second.log](build/phase2-verification/step05-2-C/input-tests-second.log)、[foundation-tests.log](build/phase2-verification/step05-2-C/foundation-tests.log)、[199件時点のclean verify](build/phase2-verification/step05-2-C/maven-clean-verify.log)。

| 最終Maven内訳 | Tests run | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| RoundDraftServiceTest（今回追加） | 48 | 0 | 0 | 0 |
| InputTokenHttpTest（今回追加） | 1 | 0 | 0 | 0 |
| UpdateCoordinatorTest（作業B） | 31 | 0 | 0 | 0 |
| OperationSessionHttpTest（作業B） | 1 | 0 | 0 | 0 |
| WebConfigTest | 1 | 0 | 0 | 0 |
| WebFoundationTest | 10 | 0 | 0 | 0 |
| Phase1ConnectionTest | 3 | 0 | 0 | 0 |
| Phase1RegressionTest | 3 | 0 | 0 | 0 |
| Phase1CandidateExchangeTest | 102 | 0 | 0 | 0 |
| **合計** | **200** | **0** | **0** | **0** |

**BUILD SUCCESS、2026-12-07 15:48:29 JST、所要1分12秒。** 作業Bまでの151件を維持し49件追加した。clean、JAR作成・repackageまで成功。[maven-clean-verify-final.log](build/phase2-verification/step05-2-C/maven-clean-verify-final.log)、[test-summary-final.json](build/phase2-verification/step05-2-C/test-summary-final.json)、`target/surefire-reports/`。

| 回帰対象 | 結果・証拠 |
|---|---|
| build.ps1 -Verify・既存Java | 計算62・入力契約7,778・永続化164＝8,004項目成功。[phase1-regression.log](build/phase2-verification/step05-2-C/phase1-regression.log)。Maven内の3 bridge testと二重にJUnit件数へ加算しない |
| Nodeデータ・DB設計 | 48枚マスタ、正常4・不正12・役41、スキーマ12項目成功。実DBはreadOnly、更新試験はメモリ内。[node-data.log](build/phase2-verification/step05-2-C/node-data.log)、[node-schema.log](build/phase2-verification/step05-2-C/node-schema.log) |
| CLI | C専用DBでinit・3人物登録・試合開始・Q保存・summary、全exit0。得点140/-135/-5、順位1/3/2。[cli-regression.log](build/phase2-verification/step05-2-C/cli-regression.log)、[cli-results.json](build/phase2-verification/step05-2-C/cli-results.json) |
| 作業A | Q、ALL-A/B/C、16成立・11加算・5除外、合計0、同等候補102件と同一計算クラス利用を既存接続テストで維持。人工配分のPhase1検証と月別0/2/4枚の接続用fixtureを区別したまま |
| 作業B | 既存31＋HTTP1件成功。単一受付・即時拒否、所有・30分境界・長時間処理・改訂・停止を維持 |
| STEP05-1 | 既存WebFoundationTest10件・WebConfigTest1件成功。CSRF・Cookie・共通エラー・未知URL・Host/Origin・未準備保護・ループバック制限を維持 |

既存のMockito／Byte Buddy・Node SQLite・CLI SLF4J警告は保持した。PowerShellによるstderr取込み表記だけで失敗判定せず、終了コード・PASS出力・JUnit XMLを照合した。

### C-7. 設計ケースとの対応

| ケースID | 今回の実施結果 | 全ケースの残件・判定 |
|---|---|---|
| P2-C30-01～02 | 奇数・重複を含む保留入力保持、切替取消・準備失敗・終了取消の保護、成功後だけNEW置換 | 基盤成功。S01移動・D04画面・実際の試合開始／再開は未実施 |
| P2-C30-03 | 取消・既知の失敗で入力／基準保持の契約を確認 | 実修正・削除の継続判定とcommit連携はD・後続業務 |
| P2-C30-04～05 | ラッチ中31分到達でも旧入力とロック保持、終了時刻更新。停止通知後は期限・通常終了・別所有取得で迂回不可。再起動オブジェクトでは未復元 | 基盤成功。実UNKNOWN・異常終了・OSロック確認・復旧は未実施 |
| P2-C50-01～02 | NEW最大1、第2NEW受付前拒否、取消／失敗は全入力保持、同一対象再利用、成功後1枠置換 | 基盤成功。不要試合のDB作成防止やcommit・記録確定との実接続はD以降 |
| P2-C50-03 | 純粋なviewで枠・フォーム・トークンを作成しない | 保存済み複数試合の実画面参照は未実施 |
| P2-C51-01～02 | NEW0＋EDIT1／NEW1＋EDIT1、EDIT2・入れ子拒否、対象・起点保持、禁止種別・NEW更新／保存受付／破棄／終了の拒否 | 基盤成功。S11・各業務URLへの接続は未実施 |
| P2-C52-01 | EDIT入力をNEWと分離、取消でEDITだけ解放、起点の入力・基準・戻り先不変 | 修正成功後の基準更新・継続不可とD04・実rollbackはD以降 |
| P2-C52-02～04 | 29:59.999／30:00.000／30:00.001、NEW・EDIT・フォーム・未受付トークン整理、長時間処理・停止中保護、EDIT終了拒否 | 基盤成功。実OperationStoreやブラウザ画面・D04の全フローは未実施 |
| P2-C53-01～03 | 古いrevision・世代・破棄済みIDの拒否。ラッチで同時受付1件、自動実行なし | draft基盤成功。直近COMMITTED再送の結果案内はDで未実装 |
| P2-C54-01～03 | setupId・revision・世代・許可操作／対象の照合、C/A/B・9回戦の保持、受付前の起点照合、既知失敗で改訂を戻さない | 基盤成功。人物・試合DB更新・二重試合／NEW作成の統合検証は未実施 |
| P2-C63-01～03 | 全C状態更新・発行・失効・期限整理が同じtryLock。処理途中の入力非公開、純読取り可能、発行の競合拒否、GETによる世代／期限更新なし | 基盤成功。全個別業務入口への適用は後続 |
| P2-C64-01～05 | HTTPの所有基盤維持、資源整理・明示終了との接続、取消保持、EDIT中終了拒否、公開失敗時停止／期限非延長 | 基盤成功。S01の操作UI・D04と両OSロックは未実施 |
| P2-C65-01 | テスト専用HTTPでCSRF欠落／不正403、操作token欠落／不正409、別所有のowner改ざん409。別種別・対象・フォーム・改訂／世代も拒否 | 基盤成功。各実DB業務入口での受け入れは未実施 |
| P2-C65-02～03 | 一回受付、同一／異内容再利用拒否、確認済み入力エラー／rollback通知でも消費済みを戻さず訂正用の最新フォームを準備 | 基盤成功。実DB結果分類、COMMITTED同一要求案内はD |
| P2-C65-04 | 許可Screen型の戻り先、他所有者への入力／照会ID非公開、秘匿toString、HTTP共通エラーへトークンを出さない | 部分検証。名前のHTML表示や業務遷移・照会URLは未実装 |
| P2-C66-01～02 | 明示失効・新世代・遅着拒否、旧要求先行／失効先行をそれぞれラッチで固定。処理中は競合拒否、解放後も旧要求を実行せず受付済みを戻さない | 基盤成功。結果案内・実業務DB更新との接続はD以降 |
| P2-C67-01～02 | 未受付だけ保持、受付後は除去、未知／消費済み／旧bootの再登録なし。Receiptは入力本体を持たない | OperationStoreの実行中1件・直近1件、保持終了／COMMITTED照合は未実装・未合格 |
| P2-C76-01～03 | 一体公開、旧フォームの拒否、EDIT自身の入力だけ変更しNEWへコピーしない基盤を確認 | A変更・B維持・R算出・影響に結び付く承認・S03遷移の個別処理は対象外で未実施 |

同時実行はCountDownLatchで実行点を固定し、後続Futureが先行解放前に終了することを確認した。失効先行の試験は実Coordinator・FormStore・OperationTokensを組み合わせ、失効直後もロックを保持したまま旧要求を試し、解放後の遅着も再確認した。読取り公開の試験ではClockの取得点で読取り側をラッチ停止し、その間に更新を完了させても、古いメタデータと古い資源、新しいメタデータと新しい資源がそれぞれ一体で取得されることを確認した。sleepの時間差に依存しない。Clockの時刻を進めて境界・長時間処理を検証し、実時間30分の待機は行っていない。

**上表の受け入れ条件全体は部分検証／未合格のまま。未実装の画面・DB結果管理を合格としていない。**

### C-8. HTTP・実JAR・実データDB

199件時点のJAR（PID6064）に加え、最終200件のJARも`run-web-dev.ps1`で起動（PID14528）。S00・CSSの200、業務GETの302、テスト用`/__test-input/form`・BのテストURL・未知URLの404、CSRFなし業務POSTの403を再確認した。正当CSRF付きでも本番業務URLは既存テストで503を維持。最終JARのBOOT-INF/classesにTest／Probeクラスがないことも確認した。

待受けは**127.0.0.1:8080のみ**。この検証セッションへCtrl+Cを送り、Graceful shutdown completeと8080解放を確認した。PowerShellのCtrl+C終了コードは1で、アプリの異常終了とは区別してログを記録する。他のプロセスは停止していない。

最終版の証拠：[http-results-final.json](build/phase2-verification/step05-2-C/http-results-final.json)、[listening-final.txt](build/phase2-verification/step05-2-C/listening-final.txt)、[jar-classes-final.txt](build/phase2-verification/step05-2-C/jar-classes-final.txt)、[development-server-final.log](build/phase2-verification/step05-2-C/development-server-final.log)、[final-check.txt](build/phase2-verification/step05-2-C/final-check.txt)。199件時点の同名接尾辞なしログも保持する。今回はHTTP・生成HTMLによる確認。実ブラウザの撮影・viewport再確認は未実施で、既存のSTEP05-1証拠を維持する。

| 実データDB項目 | 作業前 | 作業後 |
|---|---|---|
| db/hanafuda_cards.db SHA-256 | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |
| サイズ | 102400 bytes | 102400 bytes |
| 更新UTC | 2026-11-26T07:29:41.1323964Z | 同一 |
| journal / wal / shm | 全て不存在 | 全て不存在 |

共有読取りFileStreamによるSHA計算と関連ファイル確認を行い、[db-before.json](build/phase2-verification/step05-2-C/db-before.json)と[db-after.json](build/phase2-verification/step05-2-C/db-after.json)は一致した。提示済み記録値とも一致し、実DB・8テーブル・user_version=1・48枚マスタに変更なし。書込み検証は専用テストDB／メモリ内だけで実施した。

### C-9. 問題点・未実施事項・作業Dへの接続

1. 初期の新規テストのコンパイル不備・前提不備は修正済み。最終レビューで、入力と運用状態を別々に読んだ場合に異なる時点の値を組み合わせ得る点を見つけ、同じPublishedから取得する構成へ補強して回帰テストを追加した。現在の実施範囲に未解決の不合格や、実装方針の保留を要する新たな設計矛盾はない。
2. **OperationStoreは未実装。** 作業Dで受付時Receiptを実行中記録へ接続し、直近COMMITTEDの同一要求はdraftの存在・現在revision判定より前に照合する。完了記録の上限・押出し・結果ID／戻り先・異内容照合・照会の正式状態を接続する。
3. 実DBのcommit／rollback・接続終了の確認、結果不明判定、コミット後記録／メモリ反映失敗はDへ残す。現在は既知のCompletion通知とrequireRecoveryによる保護の接続契約だけで、実DB結果を判定していない。
4. 具体的な業務サービスは現在フォームの対象・起点を受付前に検証し、サーバーで検証済みのDraftSeedを準備する。`replaceNew`はDB成功や操作記録確定を検出しないため、必要な成功確認の前に呼ばない。失敗時の旧NEW保持を実トランザクションで統合検証する。
5. 基準指紋の正規化・取得は、後続サービスで設計9.2の同一トランザクションへ接続する。基準やreturnContextをクライアントからそのまま採用しない。修正・削除成功後の起点継続可否とnextBaseSnapshot反映は未実装。
6. D04の個別画面・影響内容・A変更時の新A／旧B／解除Rとの結び付き、実月別入力・段階判定、保存・修正・削除・代打・人物・試合開始等の業務機能は未実装。現在の破棄承認引数は、現フォーム・世代・対象・必要な起点参照を検証した共通処理の契約であり、各ダイアログの業務判定を代替しない。
7. SQLite初回準備、Lifecycle、OSロック、利用管理記録、復旧・バックアップ、正式Wrapper・Playwright・配布／CIの本整備は対象外。未準備保護を解除していない。実ブラウザ・新規クローン・他PC・GitHub Actions実行も今回は未実施。
8. 前章の用途不明生成物・削除済みPNGの経緯不明・標準一時領域の許容に関する申し送りを維持した。今回は整理や復元・追加削除を行っていない。

作業Cの完了条件（枠数・取消／失敗時保護・EDIT凍結と分離・旧フォーム／draft拒否・トークン発行／検証／失効・二重受付／異内容再利用／遅着拒否・共通制御／操作セッション接続・既存回帰・実DB非更新）は基盤範囲で確認した。**作業Cを完了し、この範囲で終了する。作業Dには着手していない。**

## 作業D：DB更新結果管理・異常系・統合検証（2026-12-07）

### D-1. 範囲・参照・開始状態

作業A～Cの既存実装へOperationStore、観測可能な同期JDBC更新境界、手動照会を接続した。個別業務は実装せず、既存8テーブルの専用テストDBに対する**テスト専用SQL**で共通基盤を検証した。STEP05-3のLifecycle・OSロック・パス解決・DB準備、05-4の利用管理記録、05-5の復旧コマンドは未着手。通常WebのDB未準備・更新503を維持する。

開始commit：`24e2322e627d5f5b04f4ea87fa5cfc7ef0816e89`。開始時git statusは空。commit・push・resetは実行していない。AGENTS.mdと利用者の追加指示に従い、新しいソース・文書はルート配下、生成物・ログ・専用DBはbuild/target配下へ置いた。既存の削除記録にある`phase2-test-case_P2-C42、第6章修正内容.png`は利用者から意図した削除と確認済みで、問題なし・復元対象外とする。今回の削除はない。

参照文書：AGENTS.md、[要件](phase2-requirements.md)6.4・8章、[画面設計](phase2-screen-design.md)7～8章、[システム設計](phase2-design.md)3・6.1～6.1.2・7.2・9～9.3.2・12.1.1・13・14.3～14.5章、[207テストケース](phase2-test-cases.md)全ID一覧・P2-T08/18/19/30/48～54/63～69・6章、[DB設計](db/DB設計.md)、[STEP05-1結果](phase2-step05-1-results.md)、本書のA～Cと申し送り、Phase1のSqliteDatabase/GameService・CLI・固定fixture・既存検証。

環境：Java Temurin 21.0.12.1、Maven 3.10.1、Boot 4.0.10、SQLite JDBC 3.50.3.0、Node 22.13.0、Windows NT 10.0.26300.0。依存の追加・版変更・PC全体の環境変更はない。WMIによるOS製品名照会はアクセス拒否だったため、OS版はEnvironment.OSVersionで確認した。これは機能検証の阻害ではない。JUnitのuser.homeは既存pomの`build/phase2-verification/step05-2-A/junit-home`、DのDBは`build/phase2-verification/step05-2-D/{DatabaseUpdateTest,DatabaseUpdateMvcTest}/run-*/test.db`。既存検証のDBは従来の専用領域。標準ツールの一時ファイルは既存方針の例外とし、アプリ固有の領域をプロジェクト外へ追加していない。

### D-2. 作業A～Dの構成と責務

| 作業／コンポーネント | 責務・今回の接続 |
|---|---|
| A：WebConfig・Phase1接続／回帰 | 明示したマスタ・専用既存DBから同じPhase1計算器／GameServiceを生成。自動DB生成なし。CLIと固定期待値を維持 |
| B：UpdateCoordinator | アプリ全体の非待機tryLock、単一所有者・30分期限・世代、受付から反映・公開まで同期実行。停止解除APIなし |
| B：OperationSession・UpdateView | HTTPアクセス時刻と別のlastUsedAt、内部lease所有、bootId。不変の読取り表示 |
| C：DraftStore・FormStore | NEW1／EDIT1、setup／draft／確認フォームのID・revision、EDIT中の起点保護。Dでcommit確認済みの`releaseSaved`・`applyNextBase`を追加 |
| C：OperationTokens | 現在フォームの未受付ホワイトリスト。所有・種別・対象・元改訂／世代照合、消費・明示失効。トークンと照会IDを分離 |
| D：OperationStore | 実行中1件・直近終了1件。内部lease、最小Receipt（トークン結び付きと要求SHA-256）、状態、結果ID・許可画面だけ保持。次の受付済みDB操作終了時に直近を置換 |
| D：JdbcUpdateTransaction | 明示した既存DBをmode=rwで開き、FK ON・busy_timeout・BEGIN IMMEDIATE・work・COMMIT／ROLLBACK・接続終了を観測。不存在DBは作らない |
| D：DatabaseUpdate | 1同期呼出しだけの受付追加検証・入力検証・JDBC処理・結果ID変換・commit後反映の依存。ストアへ保存しない |
| D：RoundDraftService.updateDatabase | 所有確認→直近再送照合→現フォーム等検証→消費／記録開始→観測TX→結果確定→反映を調整する共通DB入口 |
| D：status・OperationStatusController | 同一公開スナップショットを読む手動照会。status/recoveryのGETで新規セッション・フォーム・トークン・DB接続を作らない |
| SessionResources | 入力資源の終了ガード・通常整理・一体公開。Dで必要な受付済み記録の欠落検査を接続。期限整理より先に保護を確認 |

OperationStoreの記録にはdraft本体、担当者リスト、札、baseSnapshot、nextBaseSnapshot、要求の生バイト列、plan／callbackを含めない。保持上限と記録構造をテストで確認した。通常のdraft破棄は直近結果を消さない。所有終了・期限切れ後も古い記録を未受付へ変換せず、新しいleaseから参照・実行させない。再起動したサービスは新bootId・空の入力／操作記録で始まり、DBや同名人物から過去結果を復元しない。

既存`submit`はメモリ入力用の低水準コールバックであり、そのCompletionやReceiptはDBのcommit証明ではない。**後続の実DB更新は必ず`updateDatabase`へ接続する。** 既存GameServiceの例外だけからrollbackを認定したり、独自接続のサービスをwork内から呼んだりしない。GameServiceの接続引数付き業務処理・試合全体ガードの抽出は設計9.2に従って個別業務工程で行う。今回はその先行実装をしていない。

### D-3. 正常時の処理順序・nextBaseSnapshot契約

1. HTTP入口のSpring SecurityでCSRFを検証する。DB更新用入口は検証済み要求だけを共通制御へ渡す。CSRF不正は記録・世代・トークン・DBを変更しない。
2. 共通tryLockを取得し、有効な操作セッション・所有、必要な受付済み記録の整合性を確認する。直近COMMITTEDのトークン・種別・対象・フォーム種別／ID・元bootId／世代／revision・要求指紋が完全一致すれば、現在のdraft存在確認より先に既存結果だけを返す。
3. 新規要求は現フォーム、個別revision・全体世代、操作種別・対象、未受付トークン、EDIT枠・段階等の追加受付条件を検証する。拒否はDB開始前、通常の受付拒否ではトークンを消費せずlastUsedAtを延長しない。
4. 受理で世代・対象revisionを進め、トークンを消費してrunningOperationを作る。新世代とIN_PROGRESSを一体公開してからDBへ進む。受付中のメモリ障害ではDBへ進まず停止する。
5. 受付後の確定入力エラーは実行前拒否として終了する。正常なら同一接続でBEGIN IMMEDIATE→DB内ガード／検証→更新→必要なnextBaseSnapshot等取得→COMMITを行う。
6. commit／rollbackと処理・接続終了を確認してOperationStoreを確定する。commit確認済みかつ操作記録確定済みの場合だけcommit用反映能力を有効にする。
7. 同じロック内で、当該同期要求の一時結果を用いて必要なdraft反映・基準更新・保存対象解放／NEW置換を行う。継続NEWの札・担当者を維持した基準反映とEDITだけの解放を検証した。確認保持時のconfirmedRevisionも既存規則で整合させる。
8. 読取り用状態を公開し、正当通常POSTの終了時刻をlastUsedAtへ反映して、実行スレッドがfinallyでロックを解放する。停止時は期限更新で停止を解除しない。
9. 共通制御から戻った後に303・HTML表示を行う。描画失敗はDB処理結果を変更しない。

`DatabaseUpdate.work`は提供されたConnectionだけで更新・nextBaseSnapshot取得を行い、別トランザクションを開かず、commit・rollback・接続closeを自分で行わない。draftはwork内で先行変更しない。`reflect`はcommit・結果確定後に一度だけ実行される。`applyNextBase`はID／元revisionを検証して基準を反映し、必要な関連revisionを進める共通原語である。試合全体の正規化、継続可否、D04、C再検証、別試合への適用禁止等の業務判定を代替しない。取得失敗は同じTXのrollback、反映失敗は停止であり、後のGETで基準を作り直さない。

### D-4. 状態遷移・再試行・保護

| 内部状態／停止フラグ | 照会表示 | DB・入力・次要求 |
|---|---|---|
| 現在ホワイトリストのみ | 発行済み・未受付 | 読取りだけで再試行許可なし。共通POSTで明示失効後、新世代の新フォームへ |
| REJECTED_BEFORE_EXECUTION | 実行前の拒否 | DB開始なし。受付後ならトークン消費・進んだ改訂を維持。訂正した現フォームへ |
| IN_PROGRESS | 処理中 | 受付済み。ロック保持、後続即時拒否、期限・通常破棄・別所有取得で中断しない |
| COMMITTED | 保存成功 | commit・接続終了確認済み。結果記録後に一度だけ反映。直近の完全同一再送だけ結果ID／戻り先を再利用 |
| ROLLED_BACK | 失敗確定 | rollback・接続終了確認済み。旧業務入力・基準・保存済みDBを保持。消費済みトークン・revision・世代は戻さない |
| UNKNOWN＋recoveryRequired | 結果不明＋更新停止 | 全更新停止。DB行有無・実際のcommit有無・照会回数・時間で解消しない |
| COMMITTED＋recoveryRequired | 保存成功＋更新停止 | commit後の反映／公開に失敗。DBを保持し、同一再送は結果案内だけ。反映だけの再試行もしない |
| RECORD_UNKNOWN | 操作記録を確認できない | 未実行・rollbackと断定しない。保持終了・所有喪失・再起動・未知照会を含む。旧要求を新規登録しない |

COMMITTED／ROLLED_BACK／UNKNOWNの4処理状態（IN_PROGRESSを含む）と、未受付・実行前拒否・記録不明・停止フラグを区別する。画面設計の6分類の最終行「未受付／実行前拒否」は内部で別の2値として表示する。CSRF・所有・旧フォーム等の**受付前拒否**は新たな受付済み記録を作らず、以前の未受付や直近状態を改ざんしない。

同じトークンの異内容・異操作・異対象・異元改訂等は409。ROLLED_BACK要求を旧トークンで再実行しない。明示再試行には最新対象／基準の検証、新フォーム・新トークンが必要で、共通入口の追加受付条件と同一TXの業務ガードへ接続する。通常POSTの入力エラー・rollbackも終了時刻で延長するが、旧要求拒否・COMMITTED再送・GET・フォーム準備は延長しない。

UNKNOWN、commit後の記録確定／入力反映／公開失敗、必要な受付済み記録の欠落では更新停止する。物理ロックを解放した後も別トークン・別所有・別タブ、開始／終了・期限整理・draft破棄・トークン発行で解除できない。公開処理自体に例外が起きても、最後の安全な不変スナップショットを保持して停止を公開する。照会側から記録を補完したり、DB行有無で結果を確定したりしない。

### D-5. 障害注入と並行処理の実測

障害の差替えはsrc/test内のJDBC proxy・package-private接続生成依存・OperationStore差替え・MVC Viewで実施した。本番HTTPパラメータ・設定・環境変数・公開障害APIはない。最終JARにテスト／probeが混入していないことを確認する。既存期待値の変更なし。

| 障害点 | テスト側のDB | 照会／保護 | 実行回数・入力 |
|---|---|---|---|
| 所有・トークン等の受付前拒否 | 8表の論理内容不変 | 記録開始なし | SQL0、改訂／世代／期限／未受付状態不変 |
| 受付後DB開始前の入力拒否・不存在DB | 不変、DB新規作成なし | 実行前拒否 | SQL0、入力保持、消費済みtoken、改訂／世代＋1 |
| SQL途中・commit直前のwork失敗・rollback確認済み失敗 | 8表の論理内容不変 | ROLLED_BACK | work1、反映0、旧入力／基準保持、改訂／世代＋1、新フォームのみ再試行 |
| commit実行後に応答喪失 | **実際はcommit済み** | **UNKNOWN＋停止** | work1、反映0。テストの既知情報をアプリへ伝えない |
| COMMITが実行されず例外、後のrollback自体は成功 | 不変 | UNKNOWN＋停止 | commit成否が不明な境界なので通常rollbackにしない |
| rollback応答喪失 | 実際はrollback済み | UNKNOWN＋停止 | 接続を終了しても推測で解除しない |
| commit後close応答喪失 | commit済み | UNKNOWN＋停止 | 接続終了確認まで成功扱いにしない |
| commit後結果ID変換／OperationStore確定失敗 | commit済み | UNKNOWN＋停止 | 反映0、DB再実行0 |
| commit後draft反映失敗・解放後失敗 | commit済み | COMMITTED＋停止 | 一部メモリ反映の可能性を保護。過去の安全な入力表示を維持し自動補完0 |
| 反映後の不変公開失敗 | commit済み | COMMITTED＋停止 | 安全な表示を保持。以後の更新・期限整理を禁止 |
| ロック解放後の実MVC描画失敗 | commit済み | COMMITTED、停止不要 | work1・反映1。再送／照会でDB・反映の再実行0 |

各障害のテストは、専用DBの全8表・user_versionの論理スナップショット、入力／基準／戻り先、内部revision（公開が凍結された場合も含む）、全体世代、トークン集合、lastUsedAt、実行・反映・接続open/close回数、更新可否・読取り可否を比較する。画面のHTTP値だけで判定していない。実データへ障害を注入していない。

| 固定Clock・ラッチの順序 | 検証結果 |
|---|---|
| 受付後DB開始前→後続、DB更新中→後続 | 後続BUSY即時拒否、後からの自動実行0。行が別接続から見えなくてもIN_PROGRESS |
| commit後・draft反映前→後続 | COMMITTEDの記録が見えてもロック保持、後続拒否、draftの途中状態非公開 |
| 同一トークン並行、別所有者・フォーム発行・失効との競合 | 先行work1・反映1、後続0。手動照会はロック待ちなし・変更0 |
| 旧要求先行→失効 | 旧要求だけ受付、競合失効BUSY、終了後も旧tokenを戻さない |
| 失効先行→旧要求 | 旧要求0、新世代／新tokenの明示要求だけ1 |
| 正常実行中31分へ到達 | 入力・所有・記録を消さず正常終了、lastUsedAtを終了時刻へ更新 |
| UNKNOWN等で2時間経過→別所有取得／通常終了／期限整理／破棄 | 全更新停止・旧入力保護を維持、追加SQL0、状態照会可 |
| 3操作の2件終了＋3件目実行中 | running=3件目、last=2件目だけ。終了後last=3件目、1・2件目照会は記録不明、旧POSTは拒否 |
| 必須終了記録の欠落→期限到達後の更新 | 照会は修復せず、更新入口で停止。期限整理によるdraft解放を先行しない |

NEW切替についても、正常・rollback・UNKNOWN・新NEW準備失敗を独立実行し、commit・結果確定前に旧NEWを解放しないこと、成功時だけ1枠置換することを専用SQLと結合した。実試合作成や実回戦保存の業務テストとは区別する。

### D-6. 追加・変更ファイルと生成先

| 区分 | ファイル | 目的 |
|---|---|---|
| 追加 | src/main/java/jp/hanaawase/web/application/OperationStore.java | 最小記録・状態・照合・不変照会 |
| 追加 | 同/DatabaseUpdate.java、同/JdbcUpdateTransaction.java | 同期依存契約・トランザクション結果の観測 |
| 変更 | 同/UpdateCoordinator.java | draft検証前の結果再送、記録欠落保護、commit反映能力、公開失敗時停止 |
| 変更 | 同/RoundDraftService.java | 共通DB入口、操作記録と入力表示の一体公開、所有者限定の純読取り照会 |
| 変更 | 同/OperationTokens.java | 要求指紋の一度だけの算出・消費契約。未受付管理責務は維持 |
| 変更 | 同/DraftStore.java、同/InputModels.java、同/SessionResources.java | commit後の対象解放・起点基準反映、許可画面、記録整合性検査 |
| 追加 | src/main/java/jp/hanaawase/web/controller/OperationStatusController.java、src/main/resources/templates/operation-status.html | 手動status/recovery表示。フォーム・自動poll・更新処理なし |
| 追加 | src/test/java/jp/hanaawase/web/application/DatabaseUpdateTest.java | 実SQLite、固定Clock・ラッチ・障害位置・保持上限・再起動契約 |
| 追加 | 同/DatabaseUpdateMvcTest.java | 実Security/MVC/Thymeleaf接続、303、所有・CSRF、実描画失敗、状態表示 |
| 変更 | README.txt、本書 | 最新工程状態、実施結果、未実施と後続契約 |
| 生成・Git除外 | build/phase2-verification/step05-2-D/ | ログ、専用DB、CLI/HTTP証拠、比較JSON、実施票生成スクリプト |
| 生成・Git除外 | target/、build/tmp/、既存Phase1検証先 | クラス・JAR・Surefire XML・依存／ネイティブ展開・従来専用DB |

削除なし。Phase1本番ソース・既存テスト・固定期待値、DB・DDL・CSV・SQL、依存関係、通常実行設定、正式readiness・CIは変更していない。

### D-7. 自動検証・既存回帰・実JAR

**最終clean verify：JUnit258件、失敗0・エラー0・skip0、BUILD SUCCESS。2026-12-07 16:32:41 JST、1分35秒。** 作業Cまでの200件にDの58件を追加した。

| 自動テスト | 件数 | 失敗／エラー／skip |
|---|---:|---|
| DatabaseUpdateMvcTest | 4 | 0 / 0 / 0 |
| DatabaseUpdateTest | 54 | 0 / 0 / 0 |
| RoundDraftServiceTest | 48 | 0 / 0 / 0 |
| UpdateCoordinatorTest | 31 | 0 / 0 / 0 |
| WebConfigTest | 1 | 0 / 0 / 0 |
| InputTokenHttpTest | 1 | 0 / 0 / 0 |
| OperationSessionHttpTest | 1 | 0 / 0 / 0 |
| Phase1CandidateExchangeTest | 102 | 0 / 0 / 0 |
| Phase1ConnectionTest | 3 | 0 / 0 / 0 |
| Phase1RegressionTest | 3 | 0 / 0 / 0 |
| WebFoundationTest | 10 | 0 / 0 / 0 |

証拠：[最終clean verify](build/phase2-verification/step05-2-D/maven-clean-verify-complete.log)、[JUnit集計](build/phase2-verification/step05-2-D/test-summary.json)、target/surefire-reports。公開失敗の修正確認54件は[対象テスト](build/phase2-verification/step05-2-D/publication-fix-test.log)。途中の失敗はfoundation-tests.log／maven-clean-verify-final.log、修正前成功はfoundation-tests-second.log／mvc-tests.log／maven-clean-verify.logに保持した。

| 回帰／実行 | 実測結果・証拠 |
|---|---|
| build.ps1 -Verify・既存Java | 62＋7,778＋164＝8,004項目成功、exit0。[phase1-regression.log](build/phase2-verification/step05-2-D/phase1-regression.log)。Maven内の3 bridge testでも同じ既存検証を実行。JUnit件数と内部項目を二重加算しない |
| Node | CSV/SQL/SQLiteマスタ48枚一致、正常4・不正12・役41、スキーマ／制約12項目成功、両exit0。[データ](build/phase2-verification/step05-2-D/node-data.log)・[スキーマ](build/phase2-verification/step05-2-D/node-schema.log) |
| Phase1 CLI | D専用DBでinit・3人物登録・試合開始・Q保存・summary、全exit0。得点140/-135/-5、順位1/3/2。[cli-results.json](build/phase2-verification/step05-2-D/cli-results.json)・[cli-regression.log](build/phase2-verification/step05-2-D/cli-regression.log) |
| STEP05-1／A～C | 既存200件を全維持。Web基盤11、Aの108（内部Phase1検証を含む）、Bの32、Cの49。対象機能・固定期待値の削除／緩和なし |
| 最終JAR起動・HTTP | PID18468、127.0.0.1:8080のみ。S00・CSS・status/recovery 200、業務GET302→S00、不正照会ID400、CSRFなしPOST403。test-only URL404、照会GETのCookie新規発行なし。[http-results.json](build/phase2-verification/step05-2-D/http-results.json)・[listening.txt](build/phase2-verification/step05-2-D/listening.txt) |
| 終了 | 同じ起動セッションへCtrl+C。Graceful shutdown complete、PID消滅・8080解放を確認。PowerShell終了コード1は操作終了として記録。[終了確認](build/phase2-verification/step05-2-D/shutdown.txt)・[サーバーログ](build/phase2-verification/step05-2-D/development-server.log) |
| JAR内容 | BOOT-INF/classesにTest/Probe/Verificationクラスなし。[一覧](build/phase2-verification/step05-2-D/jar-classes.txt)。SHA-256=`E5C1F9BF4FD29CC466ADE1145A79713784A2422F1CBE0ACBBA9CEF7AF5D99C9B` |

既存のMockito/Byte Buddy、CLIのSLF4J、Node SQLiteの警告は変更していない。PowerShellのNativeCommandError表記と実際の終了コード／PASS／JUnit XMLを区別して確認した。実ブラウザによる新しい撮影は未実施。

初回対象テストは新規テストの非static内部型AcceptedUpdateのimport不足でコンパイル失敗した。明示importで修正し、対象125件成功、MVC4件成功、全体257件成功を確認した。最終レビューで「記録欠落を期限整理より先に検査する」「公開自体の失敗でも停止を公開する」を補強し、内部改訂・消費状態の検証と公開失敗ケースを追加した。258件の初回では継続公開障害で後続更新にも公開例外が先に出る1件が不合格となった。公開失敗後は安全な最終表示を固定して公開callbackを繰り返さず、後続更新をRECOVERY_REQUIREDで拒否するよう実装を修正した。初期ログは保持し、初期失敗を合格に含めない。

```powershell
& ./.mvn/wrapper/bin/mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
& ./.mvn/wrapper/bin/mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=DatabaseUpdateTest,DatabaseUpdateMvcTest,RoundDraftServiceTest,UpdateCoordinatorTest' test
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ./build.ps1 -Verify
& ./build/phase2-verification/step05-1/tools/node.exe samples/verify-data.mjs
& ./build/phase2-verification/step05-1/tools/node.exe db/verify-schema.mjs
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ./build/phase2-verification/step05-2-D/cli-regression.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ./run-web-dev.ps1
```

対象指定testコマンドは観点の再現方法。最終clean verifyですべて実行し、理由なく同じ組合せを上位層へ複製しない。共通障害・競合はサービス層、HTTP接続・303・描画はMVC、既存HTTP基盤は実サーバーの既存テストで確認する。Dのtest-only MVCエンドポイントは本番に存在しない。

### D-8. 全ケースの抽出・ケース別実施範囲

全76条件・207設計ケースを元表から抽出し、**ケースIDごと**に今回の範囲と残る範囲を記す。「基盤部分の検証完了」は右欄の今回範囲だけの判定であり、同じIDの業務・画面・実機条件を含む全体合格ではない。「後続の個別業務機能接続後に実施」は未実装の業務観点、「未実施」は後続の基盤工程・実環境等、「実施不能」は今回環境に実戦・2台実機・実物等がないことを示す。不合格を未実施へ言い換えない。

証拠略号：A=Phase1RegressionTest/Phase1ConnectionTest/Phase1CandidateExchangeTest、B=UpdateCoordinatorTest/OperationSessionHttpTest、C=RoundDraftServiceTest/InputTokenHttpTest、D=DatabaseUpdateTest、M=DatabaseUpdateMvcTest、W=WebFoundationTest/WebConfigTest。全てD-7の最終Maven実行に含まれる。基盤の成功だけで実業務入口の全組合せ合格を宣言しない。

後続の個別業務機能接続後に実施=63、基盤部分の検証完了=89、未実施=49、実施不能=6。基盤部分の検証不合格=0。全207件の業務・画面・実機までの合格件数としては数えない。

| ケースID | STEP05-2との関連 | 判定 | 今回の範囲・証拠 | 後続で確認する範囲 |
|---|---|---|---|---|
| P2-C01-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S01を開き登録ボタンから人物を1件登録する |
| P2-C01-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 初期一覧→全人物表示→有効のみへ戻す |
| P2-C01-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C：setupのID順・予定数、NEW・所有を保持し読取りで延長しない共通基盤 | 実S01の未送信値の保留POSTと一覧切替 |
| P2-C02-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 一覧集計とViewModelを取得する |
| P2-C02-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 平均表示と元集計値を比較する |
| P2-C02-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Qの140.0/-135.0/-5.0と担当数をPhase1サービス／CLIで照合 | S01/S13の一覧集計・ViewModel接続 |
| P2-C03-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 人物別集計を取得する |
| P2-C03-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 一覧とS13の明細を比較する |
| P2-C04-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | ALL-Aを保存→同回戦をALL-Bに修正→削除し各時点でS01・S13再取得 |
| P2-C04-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 別の正当操作で修正後、旧一覧を再取得する |
| P2-C05-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の人物制約・所属保護回帰、開始前選択保持の共通契約 | S01/D01/D02の入力境界・無効人物・表示・選択保持を実業務で確認（当該ケースの全手順） |
| P2-C05-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の人物制約・所属保護回帰、開始前選択保持の共通契約 | S01/D01/D02の入力境界・無効人物・表示・選択保持を実業務で確認（当該ケースの全手順） |
| P2-C05-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の人物制約・所属保護回帰、開始前選択保持の共通契約 | S01/D01/D02の入力境界・無効人物・表示・選択保持を実業務で確認（当該ケースの全手順） |
| P2-C06-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の論理削除・固定名／履歴保護、共通入力保持 | S01/D03からの取消・成功・直接POST、無効人物表示と成績（当該ケースの全手順） |
| P2-C06-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の論理削除・固定名／履歴保護、共通入力保持 | S01/D03からの取消・成功・直接POST、無効人物表示と成績（当該ケースの全手順） |
| P2-C06-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の論理削除・固定名／履歴保護、共通入力保持 | S01/D03からの取消・成功・直接POST、無効人物表示と成績（当該ケースの全手順） |
| P2-C07-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,B,C：Phase1の予定数／3人制約、所有・NEW枠の共通管理 | 実試合開始を共通DB入口へ接続し全境界・親・担当・枠を照合（当該ケースの全手順） |
| P2-C07-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,B,C：Phase1の予定数／3人制約、所有・NEW枠の共通管理 | 実試合開始を共通DB入口へ接続し全境界・親・担当・枠を照合（当該ケースの全手順） |
| P2-C08-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：テストSQLで旧NEW保持／一枠置換、rollback・UNKNOWN・記録／反映／描画失敗 | 実試合作成・D04・新規試合1件／旧試合保持・S09/S10を確認（当該ケースの全手順） |
| P2-C08-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：テストSQLで旧NEW保持／一枠置換、rollback・UNKNOWN・記録／反映／描画失敗 | 実試合作成・D04・新規試合1件／旧試合保持・S09/S10を確認（当該ケースの全手順） |
| P2-C08-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：テストSQLで旧NEW保持／一枠置換、rollback・UNKNOWN・記録／反映／描画失敗 | 実試合作成・D04・新規試合1件／旧試合保持・S09/S10を確認（当該ケースの全手順） |
| P2-C08-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：テストSQLで旧NEW保持／一枠置換、rollback・UNKNOWN・記録／反映／描画失敗 | 実試合作成・D04・新規試合1件／旧試合保持・S09/S10を確認（当該ケースの全手順） |
| P2-C09-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 12月それぞれで0枚、全6通りの2枚、4枚をA入力し次へ進む |
| P2-C10-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 各月の1枚／3枚を選び次へ。さらに1月1枚＋2月1枚を送る |
| P2-C11-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 同じ月を1枚→2枚→3枚→4枚と選択し、逆に解除する |
| P2-C12-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | Bで1をクリックし、次に直接POSTでB={1,3}を送る |
| P2-C12-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 保存POST本文を改ざんしてA/B同一ID重複を混入する |
| P2-C13-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | A・B入力後S04の全IDをマスタ48IDと比較する |
| P2-C13-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | CのIDを追加／除去した改ざんPOSTで確認・保存を試す |
| P2-C14-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 3配分を各別試合で入力・確認・保存 |
| P2-C15-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | Aを{1,2,5,6}へ変更承認→Bを訂正→C・3人確認し直す |
| P2-C15-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | Bを{5,6}へ変更しC確認をやり直す |
| P2-C15-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | Aの順序だけ{2,1}で送る |
| P2-C16-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S04→S05で枠・人物・札・各16枚・全48枚を確認して確定 |
| P2-C16-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | confirm-cを飛ばす／担当者確認前／古い確認のままcommit直接POST |
| P2-C17-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Q/ALL全枠・16役／4例外・親固定の計算／既存保存一致 | S06、候補表示・3人確認前の札入力拒否、NEW生成条件（当該ケースの全手順） |
| P2-C17-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Q/ALL全枠・16役／4例外・親固定の計算／既存保存一致 | S06、候補表示・3人確認前の札入力拒否、NEW生成条件（当該ケースの全手順） |
| P2-C17-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Q/ALL全枠・16役／4例外・親固定の計算／既存保存一致 | S06、候補表示・3人確認前の札入力拒否、NEW生成条件（当該ケースの全手順） |
| P2-C18-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：同一token並行／異内容拒否、破棄後COMMITTED再送、記録押出し | Qの実Web保存、取り札・人物・番号改ざんと結果画面接続（当該ケースの全手順） |
| P2-C18-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：同一token並行／異内容拒否、破棄後COMMITTED再送、記録押出し | Qの実Web保存、取り札・人物・番号改ざんと結果画面接続（当該ケースの全手順） |
| P2-C18-03 | 共通基盤／Phase1回帰 | 後続の個別業務機能接続後に実施 | A,C,D：Phase1の12回戦回帰と単回の共通解放のみ | 12回のQをWeb入力→保存し毎回枠数・最終NEW0を実測 |
| P2-C18-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D,M：同一token並行／異内容拒否、破棄後COMMITTED再送、記録押出し | Qの実Web保存、取り札・人物・番号改ざんと結果画面接続（当該ケースの全手順） |
| P2-C19-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：実SQLiteのSQL途中rollback・入力保持・新token条件・DB前拒否／UNKNOWN停止 | Qの3結果／札／役挿入を操作固有の各位置で失敗させる（当該ケースの全手順） |
| P2-C19-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：実SQLiteのSQL途中rollback・入力保持・新token条件・DB前拒否／UNKNOWN停止 | Qの3結果／札／役挿入を操作固有の各位置で失敗させる（当該ケースの全手順） |
| P2-C19-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：実SQLiteのSQL途中rollback・入力保持・新token条件・DB前拒否／UNKNOWN停止 | Qの3結果／札／役挿入を操作固有の各位置で失敗させる（当該ケースの全手順） |
| P2-C20-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：既存Q/ALL累計・競技順位・個人集計の回帰 | S07/S10等の現行DB読取り・表示へ接続（当該ケースの全手順） |
| P2-C20-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：既存Q/ALL累計・競技順位・個人集計の回帰 | S07/S10等の現行DB読取り・表示へ接続（当該ケースの全手順） |
| P2-C21-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 次回戦へ→第2回戦表示 |
| P2-C21-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 第2回戦をpBで再登録→次の入力5へ進む |
| P2-C21-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 候補取得中に別接続の変更を試験専用で挿入しsnapshotと比較 |
| P2-C21-04 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 履歴参照・再読込・過去修正で担当候補取得を誘発する |
| P2-C22-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の予定数・終了／再開回帰、保存後NEW解放の共通原語 | Webの最終回戦・S08・終了後のNEW非生成を確認（当該ケースの全手順） |
| P2-C22-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の予定数・終了／再開回帰、保存後NEW解放の共通原語 | Webの最終回戦・S08・終了後のNEW非生成を確認（当該ケースの全手順） |
| P2-C23-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C,D：Phase1修正／削除／再開回帰、同一TX一時基準のcommit後反映とEDIT解放 | 試合全体ガード・最小欠番・担当・起点継続可否を実操作に接続（当該ケースの全手順） |
| P2-C23-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C,D：Phase1修正／削除／再開回帰、同一TX一時基準のcommit後反映とEDIT解放 | 試合全体ガード・最小欠番・担当・起点継続可否を実操作に接続（当該ケースの全手順） |
| P2-C23-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C,D：Phase1修正／削除／再開回帰、同一TX一時基準のcommit後反映とEDIT解放 | 試合全体ガード・最小欠番・担当・起点継続可否を実操作に接続（当該ケースの全手順） |
| P2-C23-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C,D：Phase1修正／削除／再開回帰、同一TX一時基準のcommit後反映とEDIT解放 | 試合全体ガード・最小欠番・担当・起点継続可否を実操作に接続（当該ケースの全手順） |
| P2-C24-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | JARから48件取得→S02～S05／S11でID・月・札名・絵柄照合 |
| P2-C24-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | Java側の同梱資源検証を実行し、起動・入力利用の可否を確認する |
| P2-C24-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 画像の妥当性検証を実行し、NEW・EDITのエラー表示と進行可否を確認する |
| P2-C24-04 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | NEW・EDITでJavaScriptの読込失敗検出、エラー表示、「次へ」の操作制限と再取得後の表示を確認する |
| P2-C24-05 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 札ID・札配分・確認状態を改ざんして直接POSTする |
| P2-C25-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 次回戦へ→S02を3幅で表示 |
| P2-C25-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 担当候補表示から直接a/b/c/confirm・commitへ進む |
| P2-C26-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 履歴へ移動→回戦詳細→入力へ戻る |
| P2-C26-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S10で回戦番号順の札・役・実担当・固定名を参照する |
| P2-C27-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S09で再開→候補確認→3IDをPOST |
| P2-C27-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 未知・重複・別枠・未所属ID、古い番号／revisionで確認 |
| P2-C27-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 再開候補を表示し未選択のまま直接送信する |
| P2-C27-04 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S09から再開する |
| P2-C28-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S02修正→回戦選択S11→担当者3ID確認POST |
| P2-C28-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 全員を再計算して保存し、通常応答と応答中断後手動照会を分けて確認 |
| P2-C28-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 修正取消、rollback、対象回戦削除、基準変更を個別に試す |
| P2-C28-04 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 4ボタン・入れ子EDIT・起点NEW変更／確定・再開・代打・削除を直接POST |
| P2-C29-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S12でpDへ交代→次回戦保存→別回戦でpBへ復帰 |
| P2-C29-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S12から別枠所属／無効pZ／未知IDを直接POST。表示後有効状態変化・古い基準・旧トークン等も試す |
| P2-C29-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 現予定担当者pBを再指定する |
| P2-C29-04 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 代打登録後nextBaseSnapshot取得失敗→別試験で正常代打直後保存 |
| P2-C29-05 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 外部変更を試験専用で加え保存→代打取消／UNKNOWNも個別試験 |
| P2-C30-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：奇数保留・取消保持、一枠置換、処理中／UNKNOWN／反映失敗の期限・破棄保護 | 実画面の保留移動・D04・削除／修正と正式終了／再起動・S00（当該ケースの全手順） |
| P2-C30-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：奇数保留・取消保持、一枠置換、処理中／UNKNOWN／反映失敗の期限・破棄保護 | 実画面の保留移動・D04・削除／修正と正式終了／再起動・S00（当該ケースの全手順） |
| P2-C30-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：奇数保留・取消保持、一枠置換、処理中／UNKNOWN／反映失敗の期限・破棄保護 | 実画面の保留移動・D04・削除／修正と正式終了／再起動・S00（当該ケースの全手順） |
| P2-C30-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：奇数保留・取消保持、一枠置換、処理中／UNKNOWN／反映失敗の期限・破棄保護 | 実画面の保留移動・D04・削除／修正と正式終了／再起動・S00（当該ケースの全手順） |
| P2-C30-05 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：奇数保留・取消保持、一枠置換、処理中／UNKNOWN／反映失敗の期限・破棄保護 | 実画面の保留移動・D04・削除／修正と正式終了／再起動・S00（当該ケースの全手順） |
| P2-C31-01 | 個別業務／後続工程 | 未実施 | W：S00のHTTP回帰のみ。今回のviewport／200%撮影なし | 全S00～S13・D01～D05の固定viewport・200%実表示 |
| P2-C31-02 | 個別業務／後続工程 | 未実施 | W：既存STEP05-1表示証拠を維持。新照会画面の実ブラウザ未撮影 | Chrome/Edgeの全状態・寸法・フォーカス・実機撮影 |
| P2-C32-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | マウス選択／解除→Tab・Space・Enterで同操作→戻る・取消 |
| P2-C32-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M,W：共通エラー・手動照会・描画失敗、token／内部情報非表示 | 実氏名・全業務画面・各入力エラーのUI／ログ確認 |
| P2-C32-03 | 個別業務／後続工程 | 未実施 | －：性能は測定していない。ラッチ拒否時間の上限確認と区別 | 固定PC・48画像の20回計測とp95／最大・STEP10最終判定 |
| P2-C33-01 | STEP10実戦 | 実施不能 | 今回環境にREAL実戦記録・実物・代表者の実操作／独立手計算なし | 代表者が登録→開始→A/B入力→C→3人→保存→累計→次→最終まで操作 |
| P2-C33-02 | STEP10実戦 | 実施不能 | 今回環境にREAL実戦記録・実物・代表者の実操作／独立手計算なし | 12回連続保存し最終表示まで通す |
| P2-C34-01 | STEP10実戦 | 実施不能 | 今回環境にREAL実戦記録・実物・代表者の実操作／独立手計算なし | 回戦間履歴→サーバー終了／再開→過去修正→代打→復帰を組み込む |
| P2-C35-01 | STEP10実戦 | 実施不能 | 今回環境にREAL実戦記録・実物・代表者の実操作／独立手計算なし | 入力前に期待値固定→保存後に全項目比較→不一致を修正し再確認 |
| P2-C36-01 | STEP10実戦 | 実施不能 | 今回環境にREAL実戦記録・実物・代表者の実操作／独立手計算なし | 他参加者の端末なしで開始から最終結果まで操作する |
| P2-C37-01 | 後続の基盤工程 | 実施不能 | －：今回環境に実2台PCなし | STEP10でPC1/PC2の人物・試合・集計・修正／削除独立を実測 |
| P2-C37-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 同じ手順を別DBで実行する |
| P2-C38-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 起動→人物登録／改名／無効化→試合→札入力→保存→履歴／成績→修正／削除／代打 |
| P2-C38-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | ChromeとEdgeで主要通し操作を行う |
| P2-C38-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 作業ディレクトリを変えてJAR起動、既存CLIも実行し、Ubuntu CIでmvn verify・build.ps1 -Verify・既存Node検証・ブラウザ検証を行う |
| P2-C38-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | W：ループバック限定・Host/Origin・LAN設定拒否の既存基盤回帰 | 全業務画面の外部資源監視・LAN実接続は05-6/STEP10 |
| P2-C39-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | アプリ終了→PC再起動→未接続通常起動→履歴／成績→再開 |
| P2-C40-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 通常起動し順序・一時DB・正式公開・S00を観測 |
| P2-C40-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | DDL・マスタ投入・整合性検査の各段階で停止しS01／更新POSTを試す |
| P2-C40-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 初回起動を同時実行し両ロックとファイル数を観測 |
| P2-C41-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | DB比較資料保存→終了→両ロック取得して通常再起動 |
| P2-C41-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 通常起動し全検証と既存利用登録を確認 |
| P2-C42-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 更新前Q保存・保全→JARだけ置換→通常起動→履歴・成績・再開 |
| P2-C42-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 元DB・バックアップの内容を記録→正常終了・保全→バックアップを別未使用パスへ復元→物理／論理検証→repair-registry→復旧通常起動 |
| P2-C42-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 更新／復元を各段階で失敗させる |
| P2-C42-04 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 第6章の手動取得手順でアプリを正常終了し接続・両OSロック解放確認→日時付き未使用パスへバックアップ作成→物理／論理検証・取得記録保存→元DBで通常利用を再開し第4回戦Qを保存→バックアップを再検証する |
| P2-C43-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 通常起動→同じ利用済みパスでcreate-database=true→再読込 |
| P2-C43-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 下位の既定DB／新パスを通常指定して迂回を試す |
| P2-C44-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 通常パス指定→別試験でパス＋create-database=true→次は作成引数なし起動 |
| P2-C44-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | create-database=true、またはパスなし作成指定を送る |
| P2-C44-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 初期化直前に対象ファイルを試験専用で出現させる |
| P2-C45-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 起動して再読込・通常再起動を行う |
| P2-C45-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 正常バックアップを別未使用パスへ復元・正式登録→復旧通常起動 |
| P2-C45-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | repair-registryを実行する |
| P2-C46-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 1変異ずつ通常起動・再読込・create指定を試す |
| P2-C46-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | repair-registryで正式登録を試す |
| P2-C47-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 正常DBなしで通常起動、別パス指定も試す |
| P2-C47-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 通常再起動→repair-registry通常修復→復旧通常起動 |
| P2-C47-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | retry-initializationで失敗物保全→新処理ID・新一時DB→終了→通常起動 |
| P2-C47-04 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | retry-initializationを試す |
| P2-C47-05 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 元対象・復元先・backup・evidenceを明示しrepair-registry |
| P2-C47-06 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 各1変異で登録、誤IDを省略して再試行も試す |
| P2-C47-07 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 登録失敗→保全資料・現在記録を再照合して復旧を試す |
| P2-C47-08 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 同一コマンド再実行→別正常DB切替え／別失敗発生後に旧ID再実行 |
| P2-C47-09 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | S01/S09/S10/S13で全履歴を照合→最小欠番の3人を確認して再開 |
| P2-C48-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：手動照会全分類、停止・再送禁止、無変更・所有者非公開、新boot契約 | 実人物／試合確認先とOSロック終了・S00再検証・利用者確認（当該ケースの全手順） |
| P2-C48-02 | 共通基盤／Phase1回帰 | 後続の個別業務機能接続後に実施 | D,M：新boot旧POST拒否・照会非推定の共通契約だけ | 人物無効化の応答不明→正式再起動→S01全人物で利用者照合 |
| P2-C48-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：手動照会全分類、停止・再送禁止、無変更・所有者非公開、新boot契約 | 実人物／試合確認先とOSロック終了・S00再検証・利用者確認（当該ケースの全手順） |
| P2-C49-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：8種DBアクションを同じテストSQLで結果管理、同一再送・読取り照会 | 人物／開始／保存／修正／削除／代打の各実TX・各画面へ接続（当該ケースの全手順） |
| P2-C49-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：8種DBアクションを同じテストSQLで結果管理、同一再送・読取り照会 | 人物／開始／保存／修正／削除／代打の各実TX・各画面へ接続（当該ケースの全手順） |
| P2-C50-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D：NEW共通一枠・競合・取消保持・成功後置換、読取り非生成 | 実試合開始／再開・D04・複数保存試合のS09/S10/S13参照（当該ケースの全手順） |
| P2-C50-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D：NEW共通一枠・競合・取消保持・成功後置換、読取り非生成 | 実試合開始／再開・D04・複数保存試合のS09/S10/S13参照（当該ケースの全手順） |
| P2-C50-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D：NEW共通一枠・競合・取消保持・成功後置換、読取り非生成 | 実試合開始／再開・D04・複数保存試合のS09/S10/S13参照（当該ケースの全手順） |
| P2-C51-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：NEW0/1＋EDIT1・第2EDIT拒否・起点NEW凍結・別所有拒否 | S11からの実編集開始、実対象／人物／札固定、直接POST全入口（当該ケースの全手順） |
| P2-C51-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：NEW0/1＋EDIT1・第2EDIT拒否・起点NEW凍結・別所有拒否 | S11からの実編集開始、実対象／人物／札固定、直接POST全入口（当該ケースの全手順） |
| P2-C52-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：EDITだけの解放・起点基準反映、30分境界・31分処理・rollbackと停止保護 | 実修正／取消／継続不可D04、S01移動・画面期限案内へ接続（当該ケースの全手順） |
| P2-C52-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：EDITだけの解放・起点基準反映、30分境界・31分処理・rollbackと停止保護 | 実修正／取消／継続不可D04、S01移動・画面期限案内へ接続（当該ケースの全手順） |
| P2-C52-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：EDITだけの解放・起点基準反映、30分境界・31分処理・rollbackと停止保護 | 実修正／取消／継続不可D04、S01移動・画面期限案内へ接続（当該ケースの全手順） |
| P2-C52-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：EDITだけの解放・起点基準反映、30分境界・31分処理・rollbackと停止保護 | 実修正／取消／継続不可D04、S01移動・画面期限案内へ接続（当該ケースの全手順） |
| P2-C53-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：revision／世代拒否、同時更新即時拒否、破棄後再送の結果照合順 | 札／担当／修正／削除等の各実Controller接続・通常履歴読取り（当該ケースの全手順） |
| P2-C53-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：revision／世代拒否、同時更新即時拒否、破棄後再送の結果照合順 | 札／担当／修正／削除等の各実Controller接続・通常履歴読取り（当該ケースの全手順） |
| P2-C53-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：revision／世代拒否、同時更新即時拒否、破棄後再送の結果照合順 | 札／担当／修正／削除等の各実Controller接続・通常履歴読取り（当該ケースの全手順） |
| P2-C54-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：setup改訂・世代、開始競合、テストSQLで旧NEW保持・成功後置換 | 実S01の参加者／予定数と人物操作・試合開始・D04を接続（当該ケースの全手順） |
| P2-C54-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：setup改訂・世代、開始競合、テストSQLで旧NEW保持・成功後置換 | 実S01の参加者／予定数と人物操作・試合開始・D04を接続（当該ケースの全手順） |
| P2-C54-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：setup改訂・世代、開始競合、テストSQLで旧NEW保持・成功後置換 | 実S01の参加者／予定数と人物操作・試合開始・D04を接続（当該ケースの全手順） |
| P2-C55-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 別JVM CLIでinit・人物登録／改名／無効化・開始・保存／修正／削除・代打を各実行 |
| P2-C55-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 同じDBでWeb起動・初期化・復旧を試す |
| P2-C55-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | Web対Web、Web対各専用コマンド、専用コマンド同士を両先行順で試す |
| P2-C55-04 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | ロック取得から全処理終了までをトレースする |
| P2-C56-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 正常終了・例外終了・強制異常終了後に別JVMで取得を試す |
| P2-C56-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | ファイルを削除せずWeb／CLIを起動する |
| P2-C57-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | WebとCLIへ異なる表記で同DB指定 |
| P2-C57-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 通常CLIでDB2更新、DB1の真の読取り専用参照を行う |
| P2-C57-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 参照コマンド実行→ファイル一覧比較 |
| P2-C58-01 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | Web・CLI・初期化・復旧を実行する |
| P2-C58-02 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 領域と記録を前後比較 |
| P2-C58-03 | 後続の基盤工程 | 未実施 | STEP05-3～05-6の担当。今回は先行実装しない | 外部DBツールに関する注意と異常時案内を読む |
| P2-C59-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Phase1の全進行中所属に基づく保護と理由／試合IDの回帰 | S01・D02/D03の所属表示・無効理由・開始前選択を確認（当該ケースの全手順） |
| P2-C59-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Phase1の全進行中所属に基づく保護と理由／試合IDの回帰 | S01・D02/D03の所属表示・無効理由・開始前選択を確認（当該ケースの全手順） |
| P2-C60-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,B,C：Phase1の最新DB所属保護、共通所有・旧フォーム／世代拒否 | 古いS01と直接人物POSTを実TX内の最新所属検証へ接続（当該ケースの全手順） |
| P2-C60-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,B,C：Phase1の最新DB所属保護、共通所有・旧フォーム／世代拒否 | 古いS01と直接人物POSTを実TX内の最新所属検証へ接続（当該ケースの全手順） |
| P2-C61-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Phase1の全所属終了で解除・回戦削除による再適用の回帰 | S01/D02/D03の実画面と開始前選択保持に接続（当該ケースの全手順） |
| P2-C61-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：Phase1の全所属終了で解除・回戦削除による再適用の回帰 | S01/D02/D03の実画面と開始前選択保持に接続（当該ケースの全手順） |
| P2-C62-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 再開／欠番後の非連続NEWでpBを3人確認する |
| P2-C62-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 候補表示→確認POST→Q保存、S11過去担当者訂正も試す |
| P2-C62-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S01新規試合、S12新規代打／通常復帰、別枠担当者訂正へ直接POST |
| P2-C63-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：受付後／DB中／commit後反映前の後続即時拒否、純読取り・準備の分離 | 6章の全業務入口を共通受付へ接続し漏れをMVCで確認（当該ケースの全手順） |
| P2-C63-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：受付後／DB中／commit後反映前の後続即時拒否、純読取り・準備の分離 | 6章の全業務入口を共通受付へ接続し漏れをMVCで確認（当該ケースの全手順） |
| P2-C63-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：受付後／DB中／commit後反映前の後続即時拒否、純読取り・準備の分離 | 6章の全業務入口を共通受付へ接続し漏れをMVCで確認（当該ケースの全手順） |
| P2-C64-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：所有1件、lastUsedAt終了時更新、30分境界・31分処理・停止時の凍結 | S01開始／終了・D04・ブラウザ未送信・各業務フォームの期限表示（当該ケースの全手順） |
| P2-C64-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：所有1件、lastUsedAt終了時更新、30分境界・31分処理・停止時の凍結 | S01開始／終了・D04・ブラウザ未送信・各業務フォームの期限表示（当該ケースの全手順） |
| P2-C64-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：所有1件、lastUsedAt終了時更新、30分境界・31分処理・停止時の凍結 | S01開始／終了・D04・ブラウザ未送信・各業務フォームの期限表示（当該ケースの全手順） |
| P2-C64-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：所有1件、lastUsedAt終了時更新、30分境界・31分処理・停止時の凍結 | S01開始／終了・D04・ブラウザ未送信・各業務フォームの期限表示（当該ケースの全手順） |
| P2-C64-05 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：所有1件、lastUsedAt終了時更新、30分境界・31分処理・停止時の凍結 | S01開始／終了・D04・ブラウザ未送信・各業務フォームの期限表示（当該ケースの全手順） |
| P2-C65-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：CSRF・操作token独立、結び付き全項目・同一／異内容再送・DB前拒否・所有非公開 | 各実Mapperの正規化、実氏名HTML表示・改ざん戻り先のController検証（当該ケースの全手順） |
| P2-C65-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：CSRF・操作token独立、結び付き全項目・同一／異内容再送・DB前拒否・所有非公開 | 各実Mapperの正規化、実氏名HTML表示・改ざん戻り先のController検証（当該ケースの全手順） |
| P2-C65-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：CSRF・操作token独立、結び付き全項目・同一／異内容再送・DB前拒否・所有非公開 | 各実Mapperの正規化、実氏名HTML表示・改ざん戻り先のController検証（当該ケースの全手順） |
| P2-C65-04 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D,M：CSRF・操作token独立、結び付き全項目・同一／異内容再送・DB前拒否・所有非公開 | 各実Mapperの正規化、実氏名HTML表示・改ざん戻り先のController検証（当該ケースの全手順） |
| P2-C66-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D：未受付の明示失効、旧要求先行／失効先行、遅着拒否・実行数 | 各業務の取消ボタン・新フォーム案内へ接続（当該ケースの全手順） |
| P2-C66-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | C,D：未受付の明示失効、旧要求先行／失効先行、遅着拒否・実行数 | 各業務の取消ボタン・新フォーム案内へ接続（当該ケースの全手順） |
| P2-C67-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D：実行中1＋直近終了1、記録構造・押出し、破棄後再送、新boot旧POST拒否 | 実業務の結果ID／戻り先・プロセス再起動へ結合（当該ケースの全手順） |
| P2-C67-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D：実行中1＋直近終了1、記録構造・押出し、破棄後再送、新boot旧POST拒否 | 実業務の結果ID／戻り先・プロセス再起動へ結合（当該ケースの全手順） |
| P2-C68-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：受付→TX終了→記録→反映→解放→描画、同一TX一時基準、各障害独立 | Q保存／代打／修正の実業務TX・入力反映へ接続（当該ケースの全手順） |
| P2-C68-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：受付→TX終了→記録→反映→解放→描画、同一TX一時基準、各障害独立 | Q保存／代打／修正の実業務TX・入力反映へ接続（当該ケースの全手順） |
| P2-C69-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：純照会無変更・pollなし・停止中の発行拒否、新boot非復元 | S01全人物／履歴／成績読取り、正式終了・両OSロック・S00接続（当該ケースの全手順） |
| P2-C69-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：純照会無変更・pollなし・停止中の発行拒否、新boot非復元 | S01全人物／履歴／成績読取り、正式終了・両OSロック・S00接続（当該ケースの全手順） |
| P2-C69-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | D,M：純照会無変更・pollなし・停止中の発行拒否、新boot非復元 | S01全人物／履歴／成績読取り、正式終了・両OSロック・S00接続（当該ケースの全手順） |
| P2-C70-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：全11候補群の枠間置換102実行、藤島／桐島・全役・得点不変 | NEW/EDITのWeb入力・保存ID保持と実物判定は別途（当該ケースの全手順） |
| P2-C70-02 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A：全11候補群の枠間置換102実行、藤島／桐島・全役・得点不変 | NEW/EDITのWeb入力・保存ID保持と実物判定は別途（当該ケースの全手順） |
| P2-C71-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | A,C：Phase1の重複／未知／不足／JSON型維持、共通保留入力保持 | Webの集合化前検証、月別0/2/4・補集合・NEW/EDIT直接POST（当該ケースの全手順） |
| P2-C71-02 | 共通基盤／Phase1回帰 | 後続の個別業務機能接続後に実施 | A：Phase1の全48ID一意検証を維持。Web月別検証は未実装 | 同等候補でも同月1/3枚・全48不一致のNEW/EDIT進行／保存拒否 |
| P2-C72-01 | 個別業務／後続工程 | 未実施 | －：実物未確認。既存の画像だけでは同等組0という判断を維持 | 実物・全48画像を5条件で照合し、候補を自動認定しない |
| P2-C72-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | S02/S03案内→S04/S05確認→S11修正で比較する |
| P2-C73-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 各配分をNEW・EDITでA変更承認し、全IDと月別枚数を前後比較する |
| P2-C73-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | Aを空へ変更承認、次にAを{5,6,7,8}へ変更承認 |
| P2-C74-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | A未知ID・同一ID重複・月1／3枚を各反映しようとする |
| P2-C74-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | A反映→奇数BのままC確認を直接POST→Bを偶数へ訂正 |
| P2-C75-01 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | A={2,1}へ順序変更→次へ |
| P2-C75-02 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | D04の実解除ID・枚数を照合→編集中のAを残して取消 |
| P2-C75-03 | 個別業務／後続工程 | 後続の個別業務機能接続後に実施 | 今回の基盤だけでは当該業務条件を検証していない | 古いconfirm-c／commitを直接POST |
| P2-C76-01 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：共通ロック内の一体公開・改訂、NEW/EDIT分離と起点基準反映 | A変更の新A／旧B／解除R・D04照合・S03決定はSTEP07～09（当該ケースの全手順） |
| P2-C76-02 | 共通基盤／Phase1回帰 | 後続の個別業務機能接続後に実施 | C：共通ID/revision/世代のみ。A変更D04の結び付きは未実装 | 新A集合・旧B・解除R・影響と旧承認の詳細照合 |
| P2-C76-03 | 共通基盤／Phase1回帰 | 基盤部分の検証完了 | B,C,D：共通ロック内の一体公開・改訂、NEW/EDIT分離と起点基準反映 | A変更の新A／旧B／解除R・D04照合・S03決定はSTEP07～09（当該ケースの全手順） |

### D-9. 実データ・関連ファイルの比較

| 項目 | 作業前 | 作業後 |
|---|---|---|
| db/hanafuda_cards.db SHA-256 | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE | A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE |
| DBサイズ・更新UTC | 102400 bytes、2026-11-26T07:29:41.1323964Z | 同一 |
| DB journal/wal/shm | 全て不存在 | 全て不存在 |
| SQL2件・CSV | hash・サイズ・更新時刻を記録 | 全一致 |
| 実利用の.hanaawase・.hanaawase-lifecycle.lock | 不存在 | 不存在 |

変更前後の比較JSONは完全一致。8テーブル・user_version=1・48枚マスタを維持し、実DBの変更なし。[比較結果](build/phase2-verification/step05-2-D/protection-comparison.txt)。

専用DB以外での更新試験は行っていない。Nodeの実DB確認は読取り専用、制約・更新テストはメモリ内。実利用管理領域・OSロックファイルは作成していない。比較JSONは[変更前](build/phase2-verification/step05-2-D/protected-before.json)・[変更後](build/phase2-verification/step05-2-D/protected-after.json)。

### D-10. 問題点・未実施・後続契約

実施した基盤範囲に残存不合格はない。設計の分類・採用ルール・DB構造を独自変更していない。次の接続上の注意点と未実施範囲を残す。

1. **CSRFの記載位置：** 設計6.1.1は取得後の検証項目にCSRFを含める一方、既存B/C・SecurityConfigはSpring Securityで共通入口前に検証する。今回も既存契約を維持し、CSRF成功だけでは所有・トークン等を通せない。文書修正案は「HTTPのCSRFは前段で必須検証、共通入口はその検証済み要求に対し所有等をロック内で再検証」と位置を明記すること。設計書自体は変更していない。CSRFを迂回する本番更新入口は追加していない。
2. **Transaction境界：** 既存GameServiceは各メソッドが独自接続／TXを所有するため、外側からラップしただけではnextBaseSnapshotの同一TX取得や結果判定を保証できない。`JdbcUpdateTransaction`は共通観測境界として追加した。後続は設計9.2のConnection引数付き処理を抽出し、workの同じConnectionで既存計算・検算・競合比較を再利用する。既存例外をROLLED_BACKと推定する接続は不可。
3. **業務Mapper・入力検証：** サーバーで実要求を正規化した指紋、試合全体baseSnapshot、月別検証、D04・影響内容・継続可否、実際の結果ID／戻り先はSTEP06～09。共通Result／ReturnContextをクライアント入力から直接組み立てない。基盤だけで同名人物や同一参加者等を照合して過去結果を認定しない。
4. **画面接続：** status/recoveryの共通GETは実装済み。S01全人物表示、S09一覧、S10履歴・回戦結果、S13成績は担当工程へ接続する。現在のリンクは既存未準備ガードでS00へ戻る。照会に入力revision一致を要求せず、リンク表示だけでフォーム発行しない。停止中に更新フォーム準備や新入力へ誘導しない。
5. **再起動：** 新サービスでbootId更新・旧POST拒否・入力／記録非復元・確定DB維持を検証した。プロセス終了待ち、OSロック解放、S00の正式DB検証、利用管理記録による異常終了保護は05-3～05-6。今回は正式なrestart／recoveryコマンドやLifecycleは実装していない。同一プロセス内で現在DBを採用して更新を解禁する機能もない。
6. **未実施・実施不能：** 全業務Controllerの共通入口接続、実Q回戦のWeb保存／修正／削除／代打、12連続Web保存、全業務への障害注入、実ブラウザの今回の新規画面撮影／200%／性能、実2台PC、実物札・実戦手計算、正式Playwright・CI・新規クローン・配布オフラインは未実施。ケース別にD-8へ分類し、旧STEP05-1のスクリーンショットを今回の新画面の証拠に流用しない。

### D-11. STEP05-3への申し送り（実装は未着手）

| 層 | 取得・保持／接続位置 |
|---|---|
| LifecycleProcessLock | user.home固定位置でWeb／専用復旧コマンドの管理記録を保護。DB選択より前に取得し、Web終了まで保持する後続責務 |
| DatabaseProcessLock | 正規化DBパスのWeb／CLI共通OSロック。Lifecycleの後、DB初回準備・検証・通常利用より前に取得。Webでは終了まで、通常CLI更新では該当処理中保持する後続責務 |
| UpdateCoordinator | **今回実装済み**。1プロセス内の各通常Web更新でtryLockし、受付～JDBC結果確認～記録～draft反映・公開まで保持。その都度解放 |
| SQLite TX | 通常更新はUpdateCoordinatorの内側でBEGIN IMMEDIATE。ガード・更新・nextBaseSnapshot取得・commit／rollback・接続終了を確認 |

順序は**LifecycleProcessLock→DatabaseProcessLock→通常WebのUpdateCoordinator→SQLite**。起動や専用コマンドは通常Web更新受付前に処理し、リクエスト用UpdateCoordinatorを不要に取得しない。解放は処理・接続終了後に原則逆順。OSロックは単一Web起動・同DB CLI排他、UpdateCoordinatorはWeb内の全状態更新を守り、双方が必要である。

STEP05-3では既存CLIシグネチャを維持して全更新のJava側入口にDB別OSロックを接続し、真の読取り専用・別DB通常CLIを設計どおり扱う。ロックファイルの存在を初回判定や所有証明にしない。取得失敗で別DBへ自動切替えたり、DB・管理記録・FAILEDを更新したりしない。利用管理記録と正式readinessの統合は05-4、正式復旧は05-5へ引き継ぐ。

今回の`JdbcUpdateTransaction`のPathは**検証済み既存DBを後から明示する接続口**であり、DBライフサイクルやパス解決を先行実装したものではない。Web起動時には生成・DB接続していない。OSロックが未実装の現段階で実利用の更新を解放しない。停止状態は共通基盤自身が保持し、後続LifecycleのREADYだけで同一プロセス内のrecoveryRequiredを解除しない。

## STEP05-2総合判定

| 完了条件 | 基盤範囲の判定・根拠 |
|---|---|
| Phase1とSpring Bootの接続 | 完了。Aの明示prototype接続・同じ計算／サービスとCLI一致 |
| CLI・既存テスト維持 | 完了。Java8,004項目、Node、CLIを維持 |
| 共通更新制御 | 完了。受付～TX結果～操作記録～反映／公開まで同じtryLock |
| 単一所有・30分期限 | 完了。固定Clock・境界・処理中31分・正常終了時延長・停止保護 |
| revision・世代 | 完了。元改訂／世代／boot照合、非巻戻し、関連起点改訂 |
| NEW/EDIT共通枠・未確定入力保護 | 完了。各1枠、競合・取消／rollback保持、成功後解放／置換 |
| 操作トークン・二重実行防止 | 完了。未受付／消費／明示失効・遅着両順序・直近同一再送・異内容拒否 |
| OperationStore・結果分類 | 完了。最大2記録、4処理状態と未受付・事前拒否・記録不明を区別 |
| UNKNOWN・recoveryRequired全更新停止 | 完了。別token／所有・期限整理・破棄で解除不可、読取り照会可 |
| 障害注入・ラッチ・Clock | 完了。D54件＋MVC4件。SQL／commit／記録／反映／公開／実描画の障害を独立確認 |
| STEP05-1・A～D回帰 | 完了。最終JUnit258件・全成功、既存検証成功 |
| 実データDB非更新 | 完了。D-9のDB・関連ファイル／領域比較が全一致 |
| 後続業務の先行実装なし | 完了。通常Web更新503維持、OSロック／Lifecycle／復旧／個別業務は未実装 |
| テスト範囲・未実施明示 | 完了。207IDを基盤部分完了89、不合格0、個別業務接続後63、未実施49、今回実施不能6に分類 |
| STEP05-3申し送り | 完了。OS2層と今回のUpdateCoordinator・SQLiteの責務／取得解放順をD-11に記録 |

最終時点の基盤範囲に未解決の不合格なし。未実装の機能接続、正式再起動／S00検証、OSロック、配布・CI・実機／実戦は各担当工程で実施する。CSRFの文書表記位置、既存GameServiceとの同一TX接続、個別状態照会リンク等の注意点はD-10のとおり。

作業AはPhase1接続、Bは共通受付・単一所有・期限、Cは枠・フォーム・改訂・トークン、DはDB結果・停止・照会・統合検証を担当した。STEP05-2で許可された**共通基盤として完了**と判定する。76受け入れ条件・207設計ケースの全体合格、業務Webの完成、STEP05全体の完了とは判定しない。STEP05-3には着手せず、この範囲で終了する。

## 2026-12-08 総合レビュー・回帰検証（追記）

判定：**条件付きでSTEP05-3に着手可能**。今回実行した基盤テストに不合格はなく、確認範囲でP0・P1は発見しなかった。ただし、下記の未確認・後続接続条件を保持する。今回はレビュー・既存検証・本追記のみ。ソース・設定・期待値・DDLを変更せず、STEP05-3以降は実装していない。過去記録は保持した。

参照：AGENTS.md、Phase1要件・機能仕様・scoring-design・test-cases・step4/5結果、DB設計、Phase2要件・画面設計・システム設計・テストケース、STEP05-1/2結果、README、実際のweb/application・config・controller・テンプレート、GameService/SqliteDatabase、JUnit、build/run/development・pom・gitignore・既存CIを照合した。重点は設計6.1、9.2、D-3/D-10/D-11と実行時の契約。未実装業務の受け入れ合格を認定するレビューではない。

### R-1. 実行と証拠

生成先は `build/phase2-verification/review/`。開始時git statusは空。JavaプロセスのCIM読取りはsandbox内では拒否され、承認された読取りで確認した。起動中はVS Code Java言語サーバーPID6036のみ、対象JARの起動なし。利用者プロセスを停止していない。

| 実行 | 今回の結果 | 証拠 |
|---|---|---|
| powershell.exe -NoProfile -ExecutionPolicy Bypass -File build.ps1 -Verify | 基本62、詳細7,778、DB結合164、計8,004成功。既存検証の欠落・無効化は確認せず | review/phase1.log |
| ローカル .mvn/wrapper/bin/mvn.cmd --batch-mode --no-transfer-progress -Dmaven.repo.local=build/ci-m2 clean verify | BUILD SUCCESS、258件、Failures=0、Errors=0、Skipped=0 | review/maven.log、target/surefire-reports |
| 既存Node samples/verify-data.mjs | 48枚・正常4・不正12・役41成功 | review/node-data.log |
| 既存Node db/verify-schema.mjs | 12項目成功。実DB読取り、更新はメモリ内 | review/node-db.log |
| run.ps1 -Development -Database build/phase2-verification/review/cli-review.db -Action init / players | 両方exit0、playersは空配列 | review/cli-init.log、cli-players.log |

Nodeは既存build/phase2-verification/step05-1/tools/node.exeを再利用。Node SQLite experimental警告、CLIの既存SLF4J NOP警告は出るが検証成功。再インストール・PC全体の環境変更なし。Mavenは既存キャッシュを使用しcleanも成功。

| テストクラス（jp.hanaawase.web配下） | 担当 | Tests | Failures | Errors | Skipped |
|---|---|---:|---:|---:|---:|
| Phase1RegressionTest | A | 3 | 0 | 0 | 0 |
| Phase1ConnectionTest | A | 3 | 0 | 0 | 0 |
| Phase1CandidateExchangeTest | A | 102 | 0 | 0 | 0 |
| application.UpdateCoordinatorTest | B | 31 | 0 | 0 | 0 |
| OperationSessionHttpTest | B | 1 | 0 | 0 | 0 |
| application.RoundDraftServiceTest | C | 48 | 0 | 0 | 0 |
| InputTokenHttpTest | C | 1 | 0 | 0 | 0 |
| application.DatabaseUpdateTest | D | 54 | 0 | 0 | 0 |
| application.DatabaseUpdateMvcTest | D | 4 | 0 | 0 | 0 |
| WebFoundationTest | STEP05-1 | 10 | 0 | 0 | 0 |
| config.WebConfigTest | STEP05-1 | 1 | 0 | 0 | 0 |

A108、B32、C49、D58、STEP05-1回帰11。ブリッジ3件内の8,004検証をJUnit総数へ重複加算しない。動的・パラメータ化実行もXMLの件数で照合した。

### R-2. A～D完了条件・入口・状態の横断レビュー

| 作業 | 基盤範囲の判定 | 根拠・限界 |
|---|---|---|
| A | 充足 | Springの明示prototypeでPhase1共通計算／サービスへ接続。16役・4除外、入力・集計・CLI/DBを回帰。Web保存の完成とはしない |
| B | 充足 | tryLock単一受付、後続即時拒否、所有1件、固定Clock30分境界と処理中延長、revision/世代、読取り非更新 |
| C | 充足 | NEW/EDIT各1枠・起点保護、未確定入力保持、旧フォーム・遅着・失効・トークン結び付き。段階/月別/D04業務詳細は後続 |
| D | 充足 | 同一受付内のJDBC結果観測・記録・反映、COMMITTED/ROLLED_BACK/UNKNOWN、停止・再送・照会、障害位置別/並行検証成功 |

本番の実装済み業務Web更新入口は**0件**。全unsafe HTTP methodはSecurityConfigでCSRF検査後503の閉鎖を維持する。GETは /startup、/startup/status、/ と /players・/games・/drafts・/session の既存案内、および /operations/{id}/status・recovery。/errorは共通エラー表示。statusはgetSession(false)で、フォーム発行・期限整理・DB更新をしない。テストController・障害注入はsrc/test内で、本番公開は確認しなかった。

Java側の状態変更口はUpdateCoordinator.start/end/prepare/post、RoundDraftService.prepareSetup/prepareAction/prepareForm/issue/submit/updateDatabase/cancelUnaccepted/end。Storeの変更は同じCoordinatorの有効能力と実行スレッドを検査する。prepareは発行用の排他で期限延長なし、view/statusは不変スナップショット参照。現行本番HTTPから共通更新を迂回してDBを書ける経路は見つからなかった。ただしsubmit/postは信頼済みJavaコールバックでありDB禁止を型で強制しないため、将来の接続レビューが必要。

未実装入口：人物登録/改名/無効化、操作開始/終了、試合開始/再開/次回戦、選択・確認・破棄・編集開始/取消、保存/修正/削除、代打。STEP06～09の担当工程で各URLを共通受付へ接続し、CSRF・所有・改訂・token・対象・DB差分まで検証すること。現在の閉鎖を全業務入口の接続済み証拠にしない。

| 管理状態 | 所有責務と確認 |
|---|---|
| HTTPセッション | Servletは識別のみ。自動期限無効、アクセス時刻を業務期限へ転記しない |
| 操作セッション・owner・lastUsedAt | Coordinator配下OperationSession。内部leaseで所有固定、正常POST終了時だけ延長 |
| setupId・draftId・NEW・EDIT | FormStoreのsetup、DraftStoreの各1枠。別期限や別ロックなし |
| revision・世代・bootId | Coordinatorがlease付きRevisionとプロセスbootを管理。個別revisionと全体世代は別目的 |
| 操作トークン・OperationStore | 未受付はOperationTokens、消費済み最小Receipt/実行中1/直近終了1はOperationStore。独立した二重受付管理ではない |
| recoveryRequired | Coordinatorのみで停止保持。期限・別所有・照会・新フォームで解除しない |
| baseSnapshot・returnContext | immutable DraftSeed／Origin、結果は許可Screen。DB全体基準の組立・クライアント値の正規化は後続Mapper責務 |

正常順序は受付→世代/revision→consume/IN_PROGRESS→同一Connection TX→commit/rollback・close→記録→commit確認能力→反映/解放→一体公開/lastUsedAt→unlock→描画。rollbackでは旧入力保持、commit後反映失敗はCOMMITTED記録保持と停止、記録確定失敗はUNKNOWN停止。COMMIT例外は後続rollbackが成功してもUNKNOWN。HTML失敗はロック外でDB失敗へ変換しない。ラッチ試験は受付後・DB中・commit後反映前の後続即時拒否、同一token・失効の両順序を検証。通常31分処理は正常終了時延長、UNKNOWNは期限整理・所有移譲・破棄を拒否する。

nextBaseSnapshotはworkの同一TX内一時値、commit・記録成功後reflectで反映、取得失敗はrollback。applyNextBase単独では同一TX取得を証明できず、実業務サービスの契約・テストで保証する。既存GameService各公開メソッドは独自接続/TXなので、そのままwork内から呼ぶ接続は不可（後続9.2のConnection処理抽出が必要）。

OS責務はD-11を維持：LifecycleProcessLock→DatabaseProcessLock→UpdateCoordinator→SQLite、終了後逆順。前2者は起動/プロセスとCLI共通DB排他、CoordinatorはWeb内要求の排他。正式readinessで既存recoveryRequiredを解除してはならない。OSロックは今回実装していない。

### R-3. 問題点・未確認・整理案

| 優先度 | 問題点・影響 | 修正/確認案・担当 |
|---|---|---|
| P0/P1 | 今回の確認範囲で新規発見なし | 未実装業務・OS排他の安全性まで保証する意味ではない |
| P2 | 今回は実ブラウザ未実施。MockMvc/実HTTPとHTML描画テスト成功は見た目・200%・操作性の証明にならない | 新status画面とS00を実ブラウザで確認。正式基盤05-6、業務/性能/実機は06～10 |
| P2 | 既存CI結果は未確認。ghが未導入、GitHub Actions APIも参照不能 | 接続できる環境で対象SHAの既存runを確認。ローカル成功からCI成功を推定しない |
| P3 | 設計6.1.1はCSRFをロック取得後の検証に列挙、実装はSecurity前段（既存D-10項目1） | HTTP CSRFを前段必須と明記する文書修正案。設計自体は今回は変更せず |
| P3 | READMEの古い「次の作業」にはSTEP04/05-1予定が残り、冒頭の最新版案内と読み違える可能性 | 過去記録と現行次工程を案内上区別する案。今回は変更せず |

未使用と断定して削除すべきクラス・新規不要依存は確認しなかった。明示prototypeや将来用Action/Screenは今回の共通契約であり、業務完成を表さない。障害置換はpackage-private/テスト設定。独自計算・個別ストアロック・後続Lifecycle/OS実装は確認せず。低水準submitの誤用リスクはD-2の禁止契約として維持する。

STEP05-1は実サーバー起動とHTTPでS00、CSRF、Cookie、共通エラー、DB未準備、Host/Origin、待受127.0.0.1を回帰。JARを手動起動/終了する独立スモークと実ブラウザは今回未実施。正常起動はJUnit実サーバーで確認、正式プロセス終了・OSロック解放は05-3以降。全業務Controller・Qの実Web保存・12回連続保存・全業務への障害注入・実2PC・実物札/手計算・配布オフライン・新規cloneは未実施。これらを成功へ更新しない。

### R-4. ケース追跡・申し送り分類

D-8の207ID別「今回確認範囲／後続範囲」は保持する。今回258件再実行の結果を追加し、設計ケース全体の合格件数には変換しない。ケースごとの期待はphase2-test-cases.md、要件/画面/設計の元対応はそれぞれの対応表を正とする。以下は実装と代表メソッドを結ぶ追加索引。多数のケースを1メソッドで全体合格とする対応ではない。

| ケース群 | 設計上の基盤期待／実装 | テスト・メソッド例／今回結果 | 後続 |
|---|---|---|---|
| C17・70・71 | 全16役/除外・固定親・厳密入力／RoundCalculator・GameService | Phase1RegressionTest.fixedScoringFixtures/scoringContract/persistenceAndCli、Phase1ConnectionTest、Phase1CandidateExchangeTest：成功 | Web入力/保存・月別・実物 |
| C02～08・20～23・25～29・59～62 | 集計/人物/所属/代打のPhase1不変／GameService | Phase1RegressionTest.persistenceAndCli：164項目成功 | 業務Mapper・Connection内ガード・画面接続 |
| C18～19・48～54・67～69 | 再送非実行、結果分類/停止／RoundDraftService・OperationStore・JdbcUpdateTransaction | DatabaseUpdateTest.normalOrderClosesTransactionBeforeResultAndReleasesLockBeforeResponse、independentFaultPositionsPreserveOrStopAccordingToObservedOutcome、committedTokenCannotBeReusedForDifferentRequestIdentity：成功 | 実回戦/正式再起動/全業務 |
| C23・29・68 | 同一TXの次基準、commit後反映／DraftStore | DatabaseUpdateTest.nextBaseIsSameTransactionTemporaryValueAppliedOnlyAfterCommitAndEditAloneReleased：成功 | 実試合全体snapshot/継続可否 |
| C30・63～66・76 | 共通枠/所有/旧版拒否/失効／Coordinator・DraftStore・FormStore・Tokens | UpdateCoordinatorTest、RoundDraftServiceTest、OperationSessionHttpTest、InputTokenHttpTest全件成功。DatabaseUpdateTest.concurrentRequestsNeverWaitOrRunLaterAndReadsStayPure、cancellationAndDelayedRequestHaveExactlyOneWinner成功 | 各業務フォーム/D04/段階・A変更 |
| C31～32・65・69 | 安全なHTTP/照会、表示失敗と保存分離／SecurityConfig・OperationStatusController | WebFoundationTest全10、WebConfigTest1、DatabaseUpdateMvcTest全4成功（failedHtmlAfterCommitOnlyReplaysSavedResult含む） | 実ブラウザ・全画面/人物名/性能 |

上記群の個々のID・期待・残条件はD-8行と併読する。XMLには実行メソッド/パラメータ名を保存。新たなケース単位の厳密な1対1トレーサビリティ表は未作成であり、既存の広い群対応以上の網羅性は認定しない。

| 旧申し送り（重複は同じ責務へ統合） | 分類 | 根拠・担当・解決条件 |
|---|---|---|
| 05-1 §12の所有/Clock/期限・revision/世代/NEW/EDIT/記録、A→B/C/Dの基盤引継ぎ | E | 今回B/C/D再実行成功。業務画面の完成は別 |
| Phase1厳密JSON/CLI/既存8,004維持 | E | 両ビルド経路とCLI再実行成功。継続回帰 |
| 正式readinessまで全更新閉鎖、GET発行と読取り分離 | E/C | 現在503維持を確認。正式解放は05-4/05-5完成後の責務 |
| 両OSロック・共通パス・全CLI更新入口、起動終了順 | B | D-11。05-3で別JVM/同DB表記差・異常終了を検証しロック取得失敗時無変更 |
| DB不存在だけで作成しない、利用管理記録・6分類・S00正式状態 | C | 05-4。両ロック後再確認、FAILED停止。05-3だけで解放しない |
| 正式復旧/再起動・記録修復/復元・DB採用 | C | 05-5。停止状態から同一プロセス再解禁禁止、正式起動検証 |
| 正式Playwright/固定ブラウザ/CI/JAR/新規clone/オフライン | C | 05-6基盤、最終版は10。今回のHTTP成功で代替しない |
| CSRF位置の文書差 | C | 05-4～06接続までに記述を整合。現状は前段403を維持 |
| 実フォームCSRF/token独立、全業務入口・Mapper正規化/指紋/結果ID/ReturnContext | D | 06～09。クライアント組立を信頼せず、各入口で直接POST/異内容再送試験 |
| GameServiceの同一Connection処理・baseSnapshot・nextBaseSnapshot・D04/影響/継続 | D | 06～09。独自TXラップ禁止、同一TX取得失敗rollback/成功後反映を業務DBで照合 |
| 409/503実競合接続、S01全人物・S09/S10/S13照会先、Q保存/修正/削除/代打・12連続 | D | 06～09。担当実装後のMVC/DB差分、停止中に発行へ誘導しない |
| 新画面viewport・200%・通常ウィンドウ・実2PC・性能・実物/実戦・最終受け入れ | D | 06～10。05-1画像の流用不可。実物候補を自動同等認定しない |
| OS製品名のCIM/registry差・winver目視 | D | 10実機環境確定時に照合、対応OS合格は保留 |
| 用途不明PNG削除差分（A-3記録） | F | 今回開始時はclean、既存コミットに削除済み。今回の削除ではない。履歴から利用者意図は断定せず復元/削除しない |
| STEP05-3着手前に必須の新規修正 | A該当なし | 今回P0/P1なし。下記条件を引き継ぐ |

### R-5. DB保護・配置・Git/CI・終了判定

実DBは前後ともSHA-256 `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、UTC更新 `2026-11-26T07:29:41.1323964Z`。journal/WAL/SHMなし。開始時のハッシュ/サイズ/時刻はツール出力とreview/db-before.json、終了時も再確認。実利用 `.hanaawase` と `.hanaawase-lifecycle.lock` は終了時不存在。ただし今回この2項目の開始時スナップショットを独立保存していないため、厳密な前後比較は未実施（過去D-9の証拠と区別）。専用DB以外へ更新試験は行っていない。

生成先はbuild（専用DB/fixture/ログ/user.home/temp）とtarget（JAR/classes/Surefire）。Git除外は両ディレクトリ、ローカルMaven本体、SQLite副ファイル。実ソース/固定fixture/文書は追跡対象を確認。実装に特定PCの絶対パス追加なし、過去実施記録の絶対パスは履歴。Mavenを再移動せず、Windows全体の環境設定を変更せず、プロジェクト外へ新しいアプリ固有ファイルは作成していない。OS/標準ツール一時物の全アクセス監査は未実施。

Gitは開始時clean。b98fd57..HEADの39ファイル差分を確認（既存PNG削除1件は上記既知）。今回の追跡対象変更はこの結果文書への追記だけ。git diff --checkは追記後にも確認。commit/push/reset/cleanなし。既存GitHub ActionsはUbuntu/Java21のMaven verify＋PowerShell build -Verify、実DBコピーをrunnerから除外する構成で、本番DBに依存しないテストと整合。Node・実ブラウザ検証を含まない点はCI範囲の制限。既存CI結果は取得できず未確認、05-6のCI基盤変更はしていない。

STEP05-3着手条件：現在の本番503を維持すること、D-11の取得順/CLI共通排他を担当範囲で実装検証すること、recoveryRequiredの同一プロセス解除を追加しないこと、未実装業務/実ブラウザ/CI/実機の未確認を全体合格に変えないこと。現状の基盤は回帰成功しており05-3の設計作業を妨げる発見はないが、未確認範囲を含む無条件の全体合格とはしない。問題・制約を報告して本レビューを終了する。
