# Phase2 STEP05-4 実施結果

## 作業A：利用管理記録の実装（2026-12-08）

### A-1. 目的・照合・範囲

開始HEADは`ae2fd3de18473ca4e975f5425228571692f1ac84`、作業ツリーclean。AGENTS.md、開発方針と採用ルール、Phase2要件・画面・システム設計（12.2～12.3、14.3～14.5）、テストケース、STEP05-1/2/3結果（C-13・R補修/総合判定・S53-R03）、DB設計、既存Java/テスト/実行スクリプトを照合した。

今回はDatabaseUsageRegistryの保存・読取り・履歴・障害保全だけを実装する。ApplicationLifecycle/DatabasePreparationへの起動接続、DB状態6分類、初回許可、正式な状態遷移、通常起動での自動作成、Web READY公開、S00/ReadinessGuard、復旧コマンドは実装しない。記録モデル内のREADYは保存値でありWebの利用許可ではない。本番業務更新503、UpdateCoordinator、recoveryRequired、CSRF、固定DB接続/終了契約は維持する。

STEP05-4をA：利用管理記録、B：DB状態分類・起動判定、C：正式DB作成・状態遷移・中断保護、D：S00・ReadinessGuard・統合検証に分割した。従来の05-4は4工程全体の総称とし、既存76条件/207設計ケースと05-4全体の完了条件を維持する。既存設計に対するAの要件矛盾は発見していない。具体的なJSONキー/不変条件/保存資料は設計の論理項目と安全要件を実装契約へ具体化し、phase2-design.md 12.2.1.1へ記録した。

### A-2. 保存形式とインターフェース

- 固定保存先：元のLifecycleProcessLockが保持する正規化homeの`.hanaawase/config/database-state.json`。任意のhome/別の保存先を渡すAPIはない。open/readはユーザー領域を作成しない。
- 記録形式：UTF-8 JSON、formatVersion=1、revisionは非負64bit整数（初回0、更新ごと＋1）。DBのuser_versionとは独立。自動形式移行なし。形式0/2・廃止状態は拒否する。
- 状態：UNINITIALIZED / INITIALIZING / READY / FAILEDのみ。現在DB・利用済みパス一覧・最後の処理ID・追記専用Event履歴を保持する。UNINITIALIZEDは現在/過去利用・処理・履歴が空の記録だけ。
- Event：UUID、action、対象DB、一時DB、工程ラベル、失敗理由、時刻、復旧情報。進捗更新も新Eventとして追記し、元Eventと利用済みパスを削除・上書きしない。新しい対象を準備中は旧現在DBを保持できる。
- 復旧情報：元DB・元処理ID・復元/登録日時・結果・backupの対象/日時/schemaVersion=1/検証記録/hash・保全資料の対応を保持するDTO。復元や登録の実処理・許可判断は追加しない。
- 厳格な読取り：キーの欠落/未知キー/重複/末尾JSON、型の暗黙変換、非絶対/非正規化パス、不整合な現在DB・履歴・処理を拒否する。過去のDBが消失していても履歴パスを実体解決し直したり破棄したりしない。

| API | 契約・後続での用途 |
|---|---|
| `DatabaseUsageRegistry.open(lifecycle)` | 保持中の元Lifecycleロックのhomeに固定し、別homeのロックによる誤保護を防ぐ |
| `read()` → Snapshot | 元Lifecycleロックが必要。Kind/record/failure/evidenceを返す。Snapshotの所有者と読取り時バイトは非公開で、別インスタンスへ転用できない |
| 同一JVMの並行呼出し | 元Lifecycleロック単位の共通モニタで別インスタンス間も直列化し、古いSnapshotでの上書きを防ぐ |
| Kind | PRESENT / MISSING / CORRUPT / INVALID_FORMAT / ACCESS_UNAVAILABLE / UNSUPPORTED_FORMAT / HISTORY_UNKNOWN。MISSINGをUNINITIALIZEDへ変換しない |
| `save(snapshot, databaseLock, next)` | 両ロックを要求。最新原本とsnapshot、revision、追記履歴、新しい対象/利用済みパス/現在DB変更とDBロックの一致を再確認して保存 |
| SaveResult | SAVED / REFUSED / NOT_SAVED / UNCONFIRMED、原因例外、保全/予定ファイルのパス。SAVED以外を成功としてDB変更やREADYへ進めない |

履歴欠落、未完了intent/pending、原本不在でも過去の保存資料がある場合はHISTORY_UNKNOWN。Snapshot.evidenceにintent/pending/previous/doneを返す。領域だけの残存、外部DB・一時DB・バックアップとの照合を含む初回/履歴不明の最終判定はBが担当する。破損等のSnapshotからの通常保存は拒否し、明示修復は05-5へ残す。Aのsave自体はDBの構造・データ・作成許可・遷移を判定しない。

### A-3. 原子的保存と失敗保全

両ロック下で原本の再照合後、同じconfigディレクトリに保存試行UUIDを付けた次のファイルを使う。このUUIDとJSON内の初期化/復旧処理IDは別で、JSONを介して対応を確認できる。

1. `.intent`へ保存予定JSON全体をCREATE_NEW・force(true)・closeで記録する。一時書込み失敗時にも、分かる範囲の対象/処理情報を残す。
2. 既存原本があれば`.previous`へ生バイトをCREATE_NEW・force/closeして保全する。
3. `.pending`へ予定JSONを書きforce/closeする。両ロック・パス・原本を再確認する。
4. `.pending`を原本へATOMIC_MOVEで置換し、原本のバイト一致を確認する。非原子的な上書き/コピーへ切り替えない。
5. `.intent`を`.done`へ原子的に改名できた場合だけSAVEDを返す。旧`.previous`と完了`.done`を自動削除しない。

一時書込み・保全・force/close応答の失敗はNOT_SAVED。原子的置換非対応もNOT_SAVEDで停止し、フォールバックしない。置換成否不明・置換後確認不能・完了資料保存失敗はUNCONFIRMED。置換後の障害でも旧原本の生バイトは`.previous`に残る。失敗したインスタンスの再保存を禁止し、残存intent/pendingは次回readでもHISTORY_UNKNOWNにする。処理途中の記録・失敗物を削除したり、原本を旧版へ自動的に戻したりしない。

保存の対応境界はWindows・JDK21既定provider・ローカルNTFS。新規依存やOS全体の設定変更なし。ストレージ電源断時の全永続性・任意FSへの原子的置換を保証する実装ではない。起動側は失敗時にDB/資料を保持して停止する契約をB/Cで接続する。

### A-4. 変更ファイル・配置

| ファイル | 変更 |
|---|---|
| src/main/java/jp/hanaawase/web/lifecycle/DatabaseUsageRecord.java（新規） | 4状態、現在/過去パス、Event/復旧/backup情報、不変条件と不変リスト |
| 同RegistryCodec.java（新規） | 既存Jackson 2による厳密なJSON読取り/書込み。日時・UUIDを明示変換し、追加モジュール不要 |
| 同DatabaseUsageRegistry.java（新規） | 元ロック束縛、読取り分類、比較付き保存、原子的置換、旧記録・失敗資料保持、後続向け結果 |
| src/main/java/jp/hanaawase/lifecycle/LifecycleProcessLock.java | 取得済みの元homeを保持し、ロック健全性確認付きhome()を追加。取得/解放順序とパスは変更しない |
| src/test/java/jp/hanaawase/web/lifecycle/DatabaseUsageRegistryTest.java（新規） | 37実行の独立した保存/異常/競合/保全テストと専用JVM worker |
| 開発方針と採用ルール.txt / phase2-requirements.md / phase2-screen-design.md | 05-4-A/B/C/Dの工程表へ更新。機能・画面・受け入れ条件は削減しない |
| phase2-design.md / phase2-test-cases.md | 保存形式/契約、工程分担と既存ケース対応・追加回帰 |
| phase2-step05-4-results.md（新規） | 本記録 |

削除なし。DBの8テーブル/DDL/札マスタ/得点計算、pom/依存/CI/実行スクリプト、ApplicationLifecycle/Preparation/UpdateCoordinator/Securityの実処理は変更しない。新規ソース/テスト/文書はGit対象、専用DB/home/tmp・保存障害資料・ログ・lintクラス・Nodeミラーは既存Git除外のbuild/phase2-verification/step05-4-A、JUnit等は既存build/tmpとtargetへ配置した。実利用領域・既存バックアップへの操作なし。

### A-5. 検証・設計ケースとの対応

全新規テストは専用home/既存DBを生成し、DB本体のバイト列・mtime・journal/WAL/SHMが変わらないことを検査する。Windowsの実NOSHARE_READでアクセス不能を再現し、IO差替えはtestソースだけで一時書込み・置換・応答喪失・確認失敗を注入した。実利用版に障害URL/設定は追加しない。

初回33件は32成功/Errors1（registry-test.log）。子JVM成功後のテスト自身が、すでに解放した元ロック経由でpath()を呼んだためで、直接の保存済みパスで検査するようテストを訂正した。Lifecycle競合とDB競合の2条件へ拡充した34件はすべて成功（registry-test2.log）。その後、原本消失＋保全資料と空ファイルの境界を追加。空ファイルがJacksonのMissingNodeを返す条件で分類がINVALID_FORMATとなる失敗1を検出し（final-registry.log）、期待値CORRUPTを維持してcodecを補修した。最終36件はFailures/Errors/Skipped各0（final-registry2.log）。失敗ログを削除せず保持する。

最初の全回帰は441件すべて成功（final-maven.log、first-full-reports/）。並行呼出しの横断確認では、同一Lifecycleロックを共有する別Registryインスタンスが、同じ旧原本を比較して両方SAVEDになる条件を追加テストで再現した（concurrent-before.log：1件Failures1、REFUSED期待に対してSAVED）。原因はインスタンス単位の同期だけでは、同じプロセス内で共有するOSロックの所有者同士を直列化できないこと。read/saveを元Lifecycleオブジェクトの共通モニタへ統一し、旧Snapshotからの後勝ち上書きを防いだ。修正後は同じ順序注入テストを含む37件すべて成功（final-registry3.log）。保存対象は全て専用領域で、実利用記録への影響なし。最終ソースの全回帰はfinal2-maven.logの442件すべて成功と確認し、A-7に確定記録した。

| ケース群 | 新規実行数 | 対応 |
|---|---:|---|
| 4状態保存/読取り/再読込み、現在/過去/元失敗/復旧/backup情報 | 2 | S54A-01/02、P2-C41-01/02・42-03・47-01/05の記録部分 |
| 不在/空/破損/不正形式/非対応/履歴不明/アクセス不能 | 18 | S54A-03/04/06、P2-C46-01/02・47-01・58-02。15変異＋アクセス1＋不在と資料2 |
| 一時書込み/保全/force応答/置換失敗/成否不明/事後確認/完了資料 | 8 | S54A-05、P2-C42-03・47-07 |
| 必要ロック/スナップショット/履歴保護、同一/別JVMの競合・解放後保存 | 9 | S54A-07/08/09/10、P2-C41-01/02・47-05/08・55～58。ロックscope1＋履歴5＋別JVM2＋同一scope並行1 |

上記はDatabaseUsageRegistryの基盤だけの合否。実際の起動分類、正式状態遷移、S00/READY、復旧コマンド・復旧の冪等性等の既存設計ケース全体を合格としない。

実行コマンド（プロジェクトルート。Maven/Phase1を同時に実行しない）：

```powershell
& ./.mvn/wrapper/bin/mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=DatabaseUsageRegistryTest' test
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ./build.ps1 -Verify
& ./.mvn/wrapper/bin/mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
& ./build/phase2-verification/step05-1/tools/node.exe build/phase2-verification/step05-4-A/prepare-node.mjs
& ./build/phase2-verification/step05-1/tools/node.exe build/phase2-verification/step05-4-A/node-fixture/samples/verify-data.mjs
& ./build/phase2-verification/step05-1/tools/node.exe build/phase2-verification/step05-4-A/node-fixture/db/verify-schema.mjs
git diff --check
```

Phase1単独の厳格コンパイルと全8,004項目は成功、exit0（phase1.log、phase1-exit.txt）。新規3クラスも既存依存のclasspathで`javac --release 21 -encoding UTF-8 -Xlint:all -Werror`成功（registry-lint.log、出力先lint-classes/）。Nodeは過去工程の検証専用22.13.0を再利用し、元スクリプト・固定入力をそのままコピーした隔離ミラー/専用DBで実行した。データ48枚/264点・正常4・不正12・役41、スキーマ12項目、両exit0（node-data.log、node-schema.log、node-exits.txt）。既存SLF4J NOP/Node SQLite experimental警告は検証失敗ではない。

### A-6. 05-4-Bへの申し送り・未実施範囲

- AのMISSINGだけで未利用を決めない。Lifecycle取得後の領域作成前snapshotと、DBロック後のDB/記録/一時DB/backup/保存資料を再照合する。HISTORY_UNKNOWN・破損・アクセス不能・非対応は書換えず停止する。
- DB選択へ渡す現在DBは読取りで確認した値を共通パス管理へ渡す。過去パスが不在でも履歴を保持し、検証前に新現在DBへ切り替えない。
- Aの構造整合性は遷移許可ではない。Bで6分類とS53-R03の正式な工程/原因結果を定義し、CでCreationAuthorityの正式許可＋INITIALIZING保存成功後だけPreparationを呼ぶ。UNCONFIRMED/NOT_SAVEDはDB作成や利用開始の根拠にしない。
- DでS00/ReadinessGuard、メモリと永続FAILED、通常操作の受付を統合する。永続READY値だけでWeb READYを公開しない。S53-R01の終了未確認/両ロック保持、既存recoveryRequired停止を維持する。
- 意図/原本/旧生バイト/一時候補/完了資料を照合する修復、資料の退避/削除方針、実backupの検証・復元・ID照合・冪等性は05-5。AのDTO/読取りは復旧許可や結果の再検証を代行しない。
- Linux/非対応FSでの保存、ストレージの電源断・native force/close故障の実測、実ブラウザ/実機/CI/配布の再検証は未実施。追加のWindows保存テストは非対応OSで対象外とし、既存のテストは無効化しない。

最終の全回帰・保護対象照合とAの完了判定は次節のとおり。05-4-B以降には着手していない。

### A-7. 最終検証・保護対象照合・完了判定（2026-12-09確定）

中断前の最終ソースについて、2026-12-08 15:39完了の`final2-maven.log`、終了コード0、Surefire XML全20クラスを照合した。再開後はアプリのソース・テストを変更せず、未完了だった実JARのHTTP確認、保護対象照合、証拠集約と本結果文書の確定を実施した。

| 検証 | 最終結果 | 証拠（build/phase2-verification/step05-4-A/配下） |
|---|---|---|
| Mavenオフラインclean verify | **442件成功、Failures/Errors/Skipped各0、BUILD SUCCESS、exit0** | final2-maven.log、final2-maven-exit.txt、final-reports/、final-tests.json、final-totals.json |
| 既存回帰の維持 | STEP05-3-Rの既存19クラス・405件を維持し、Registry37件だけを追加。既存テストの削除・無効化・弱体化なし | final-tests.json、final-totals.json、既存テストソースのGit差分なし |
| Registry単独・同一/別JVM競合・障害保全 | 37件成功、Failures/Errors/Skipped各0 | final-registry3.log、final-registry3-exit.txt |
| Phase1単独・厳格コンパイル | 全8,004項目成功、exit0 | phase1.log、phase1-exit.txt |
| Registry本番3クラスの厳格コンパイル | --release 21 / -Xlint:all / -Werror成功、exit0 | final-registry-lint.log、final-registry-lint-exit.txt、lint-classes/ |
| Nodeデータ/スキーマ | 48枚/264点・正常4・不正12・役41、スキーマ12項目成功、両exit0 | node-data.log、node-schema.log、node-exits.txt |
| 実配布形式JARのHTTP | 下記21項目成功、loopbackのみ。専用homeに利用者データ領域/管理記録/DBを作成しない | http-summary.json、http-0f56e52a-9996-46bf-acfa-847aca07c8df/http-results.json、同server.log |
| JAR内容 | 固定リソース3点が元ファイルと一致。新規実装とLifecycleProcessLockの計17classが同じ最終Mavenビルドのoriginal JARと一致。Test/Probe/Workerの本番class混入0 | jar-check.json |
| 保護対象 | 作業前後のhash・サイズ・更新時刻・不存在が一致、MATCH | protected-before.json、protected-after.json、protection-comparison.txt |
| 差分の書式 | git diff --check成功 | diff-check.log、diff-check-exit.txt |

実HTTPの21項目は、S00/状態表示2、CSS1、業務GETのS00への302誘導7、未知操作の状況/回復照会2（セッションcookie非生成）、不正UUID400を1、テスト専用URL非公開404を3、CSRFなしPOST403を3、外部Origin403と外部Host400を各1。S00はno-storeでREADYを表示せず、127.0.0.1:8080だけで待受ける。正当CSRF付き業務更新503、HTTPセッション境界、通常終了と接続終了不明時のロック保持は最終Maven回帰で確認しており、本番JARへトークン取得用のテスト口は追加していない。HTTP確認に使った専用JVMだけを終了し、他の利用者プロセスは停止していない。このHTTP実行の終了は強制終了であり、正常終了の実測とは数えない。

JARのSHA-256は`368B3413129EB3926E75628A6E54E41F11456DAC5EA48BDAFD4D593AC8269DB6`。再開時の`target/classes`は全回帰の後に再生成されており、JAR内classとバイト列が異なったため、最終Maven処理が残した`target/hanaawase-1.0.0.jar.original`を比較元に使用した。original JARと実行JARの実装は一致し、実HTTPでもこの実行JARを使用した。生成済みclassの違いをアプリソースの変更やテスト失敗とは扱っていない。

実DB `db/hanafuda_cards.db`は作業前後ともSHA-256 `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、更新UTC `2026-11-26T07:29:41.1323964Z`。journal/WAL/SHM/DBロックは前後とも不存在。DDL2点と札CSVもhash・サイズ・更新時刻不変。実利用homeの`.hanaawase`と`.hanaawase-lifecycle.lock`は前後とも不存在。既存バックアップに対する操作・実利用DBへの異常注入はない。

再開後に作成/更新した検証用スクリプトは`verify-http.ps1`、`verify-jar.ps1`、`summarize.ps1`で、すべて上記Git除外の証拠領域に配置した。検証用home/tmp・HTTPログ・保護対象snapshot・レポート複製も同領域、本番形式JARとMaven出力は既存`target/`。プロジェクト外のアプリ固有ファイル作成・削除、OS全体の環境設定変更は行っていない。

**STEP05-4-Aは完了。** 保存・読取り・履歴保持・原子的置換・失敗保全の基盤で未解決の検証失敗はない。A-6に列挙した05-4-B/C/Dと05-5以降、非対応OS/FS・実ブラウザ/実機/CI/配布の正式検証は未実施のまま申し送る。今回の実JAR確認はHTTPと内容の追加回帰であり、05-6の正式配布検証完了を意味しない。05-4全体完了や通常Web利用の許可は判定しない。

## 作業B：DB状態分類・起動判定（2026-12-09）

### B-1. 目的・範囲

開始はmain / `2093c3c51c759079374eb5ccc9df878faf906586`、clean。AGENTS・最新状態、設計12.2/12.3/14.3、関連ケース、05-3 C-13/R補修、Aの保存契約/申し送りと現行実装を照合した。状態ファイルの古い基準HEAD/文書差分表記を開始時に整理した。今回は手順1～9の判定だけ。正式作成・INITIALIZING保存・CreationAuthorityの正式接続・READY/ReadinessGuard・復旧は実装しない。

### B-2. 実装概要・判定条件

DatabaseStartupDecisionをApplicationLifecycleの本番（明示Java許可アダプタなし）起動へ接続した。Categoryは承認済み6分類、Candidateは後続の候補、Stage/Reasonは停止・判定不能の診断。Registry Kind/状態・Verifier Verdict/Cause・元例外を保持する。具体的な対応は設計12.2.1.2。候補だけでDB作成・登録・通常利用へ進まない。

領域作成前状態と管理記録を保持し、明示→記録→既定の順で共通パスを選択する。ロック直前・取得後・検証後に選択先/記録/ユーザーデータ領域/関連DB・一時DB・backupを再照合する。ファイル内容・属性・ディレクトリ実体を比較し、今回のロック用ディレクトリ/隣接lockと以前からの領域を区別する。変化はSTATE_CHANGEDで停止。MISSING単独・領域のみ残存・FAILED等の別パス回避・利用済みパスの再作成を許可しない。記録のない正常な既存DBは全検証後の正式登録候補として残す。

版0/2/未知版・構造/マスタ不正を非対応、形式/物理/保存論理不正を破損として、INVALIDの場合だけ分類する。UNVERIFIABLEは元の原因を残して停止し、破損確定へ変換しない。空パスはPATH_SELECTION/INVALID_CONFIGURATION（INVALID_PATH）、Lifecycle競合はLIFECYCLE_LOCK/LIFECYCLE_CONFLICT（LOCK_REQUIRED）。ProcessLockConflictExceptionは観測した競合を既存IOException契約内で区別するために追加し、アクセス/形式障害から競合を推測しない。

### B-3. 変更ファイル・配置

| ファイル | 内容 |
|---|---|
| web/lifecycle/DatabaseStartupDecision.java（新規） | ロック順・観測/再照合・6分類/候補/診断・スコープ付き結果 |
| lifecycle/ProcessLockConflictException.java（新規）、ProcessFileLock.java | 競合だけを型付きで通知。取得/解放契約は維持 |
| web/lifecycle/ApplicationLifecycle.java、web/config/WebConfig.java | 判定接続・作成指定の読取り・元原因伝達。503と未許可状態、接続終了未確認時のロック保持を維持 |
| web/lifecycle/DatabaseStartupDecisionTest.java（新規） | 独立した初回/記録/DB/競合/再確認/流用拒否・原因保全試験 |
| web/lifecycle/WebLifecycleProcessTest.java | 通常Webのfixtureを作成指定falseへ整理。作成フラグ単独で作成しない試験はwebWithCreationFlagでtrueを維持。既存期待値・11実行を維持 |
| phase2-design.md、phase2-test-cases.md | B契約・S54B-01～14と既存ケースの担当部分を追加。既存207行・76条件は維持 |
| phase2-current-status.md、本書 | 最新状態更新、Aを保持してBのみ追記 |

Javaのパスはsrc/main/java/jp/hanaawase/、テストはsrc/test/java/jp/hanaawase/配下。削除なし。8表/DDL/CSV/得点計算/依存/pom/CI/既存実行スクリプトを変更しない。検証用DB/home/tmp・ログ・レポートはGit除外のbuild/phase2-verification/step05-4-B（以下B証拠領域）、既存テスト固有のbuild配下、targetへ配置した。

### B-4. 受け入れ条件・ケースとの対応

| 今回確認する部分 | 対応 |
|---|---|
| 初回候補・作成前状態・正常既存DB・未管理DB登録候補 | P2-C40-01/03・41-01/02、S54B-01/02 |
| 利用済み/過去処理対象不在・明示指定/作成指定・優先順位 | P2-C43-01/02・44-01/02・57-01、S54B-03/04 |
| 記録異常/不明/中断・領域/一時DB/backup保全・別パス回避拒否 | P2-C47-01/07・58-02、S54B-05/06 |
| 破損/非対応/検証不能の区別 | P2-C45-01・46-01、S54B-07/08 |
| ロック前後/検証後の変化・元スコープ/対象への束縛 | P2-C40-03・44-03・47-07/08・55～58の判定基盤、S54B-09/10 |
| 別JVM競合・失敗時非更新・R03分類・R01維持・実Web結合 | P2-C55～58と既存更新回帰、S54B-11～14 |

ケース全体の正式作成/保存/READYはC/D、復旧・冪等性は05-5、配布/実機は05-6/10。Bの成功を既存207ケース全体の合格へ換算しない。

### B-5. 最終検証結果・証拠

| 検証 | 結果・日時（JST） | B証拠領域 |
|---|---|---|
| Maven全回帰（外部参照4ケース追加前） | 2026-12-09 11:46:23、21クラス506件、成功505・Failures1/Errors0/Skipped0、BUILD FAILURE・exit1 | final-maven.log、final-maven-exit.txt、first-full-tests.json、first-full-totals.json、first-full-reports/、source-under-first-full-test.json |
| 最新B担当 | 2026-12-09 11:52:46、68件成功、Failures/Errors/Skipped各0、BUILD SUCCESS・exit0 | decision-final.log、decision-final-exit.txt、decision-final-totals.json、decision-final-reports/、source-final-tested.json |
| 既存S53-R01・更新・実Web等 | 上記全回帰で旧20クラスの実行数を維持。終了25・DB検証66・記録37・OSロック10・Web起動11等は成功。不合格は旧領域非作成期待1件 | first-full-reports/、first-full-totals.json |
| Phase1単独 | 2026-12-09 11:49頃、厳格コンパイルと8,004項目成功・exit0 | phase1.log、phase1-exit.txt |
| Node | 2026-12-09 11:32頃、48枚/264点・正常4/不正12/役41・スキーマ12項目成功、両exit0 | node-data.log、node-schema.log、node-exits.json |
| 本番変更5クラスの厳格コンパイル | 2026-12-09 11:51頃、Java21 -Xlint:all -Werror成功・exit0 | lint-isolated.log、lint-isolated-exits.json（target/classesを使わず別コンパイルした依存classを使用） |
| 保全・静的確認 | 76条件/207ケースと工程表、旧A結果のbyte prefix、変更範囲、実データ不変・diff --checkを確認 | final-checks.json、protection-comparison.txt、results-A-prefix-comparison.json |

全回帰の残存1件がS54B-R01。最新の外部参照4ケース追加後の全体回帰は、同契約の確定後に必要であり、追加後510件を実行済みとは記録しない。全回帰不合格のため今回のJAR生成・配布確認も成功扱いしない。

実行は既存ローカルMaven/依存キャッシュを使うoffline clean verify、build.ps1 -Verify、既存Node22.13.0の隔離ミラー。MavenとPhase1は同時実行しない。クラス別件数・ソースhash・終了コード・日時はB証拠領域へ保存した。過去のA/05-3の成功を今回の再実行へ流用していない。

### B-6. 実利用データの保全

開始前と検証後のprotected-before/after.jsonは一致（protection-comparison.txt=MATCH）。実DBは102400 bytes、更新UTC 2026-11-26T07:29:41.1323964Z、SHA-256 A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE。journal/WAL/SHM/DB lock、実利用homeの管理領域・Lifecycle lockは前後不存在。DDL2点・札CSVもhash/サイズ/mtime不変。既存backup操作なし。既存ソース・固定fixture・CI/依存/実行スクリプトの無関係変更、削除、commit/push/reset・ステージ操作は行っていない。旧A結果は元の19449 bytesをそのまま保持し、prefix hashで照合する。

### B-7. 問題・補修・未実施

新規51実行の初回はFailures0/Errors13。保全比較ヘルパーがWindowsのロック中.lockを読んだためで、ロック自体は所有/競合で検証し、DB・記録のhash比較を維持してヘルパーを訂正した（decision-clean.log、decision-first-reports/）。57件へ拡充後は全成功した。

既存結合98件ではS53-R01の10条件が失敗した（decision-integration.log、integration-before-repair-reports/）。新判定の停止時にVerifier.Result.failureをLifecycleへ渡しておらず、ロックは保持したが元例外・抑制情報が診断から欠落した。判定結果にVerifierの元失敗を保持し、別の観測失敗が重なった場合も併せて残すよう補修した。既存25件の期待は変更せず、初回全回帰で25件すべて成功を確認した。新規の原因伝達assertも追加した。

非cleanの最初のtestCompileでは後から再生成されたtarget/classesとの不整合を検出したため、既存のcleanで再コンパイルした（decision-first.log）。アプリ仕様の変更や期待値緩和で回避していない。失敗ログは保全する。

Linux/他FS・配布先権限、native close/ストレージ故障/電源断、正式CI/配布オフライン/実ブラウザ/実機/実戦は今回未実施。異常はテスト用Hooks/JDBC proxy、競合は実子JVMで確認した範囲。外部ツールの協調排他迂回・データ領域全削除時の検出限界を維持し、任意の外部操作を防止したとはしない。


**S54B-R01（工程阻害・確認待ち）：** 旧DatabasePreparationTest.productionDoesNotCreateMissingDatabaseOrUserAreaAndNeverGrantsReadyは、起動後も.hanaawase自体の不存在を要求する。今回指定の手順7は隣接DBロック取得用の領域準備を要求するため、全回帰ではこの期待だけが不合格となった。作成前snapshot(false,false)、AUTHORIZATION_REQUIRED、DB/管理記録非作成、更新拒否は維持されている。AGENTSの「既存テストの削除・無効化・期待値の緩和によって合格させない」に関わるため、利用者へ確認し、旧テストは未変更。具体案はtest-contract-proposal.mdとproposed-test-contract.patch（未適用）へ保存した。提案は2ディレクトリと隣接lockだけの完全一致、正式DB/記録/一時DB非作成、元の両ロック・未許可状態の厳密確認である。承認後の整合・再検証、または既存非作成条件を維持する接続範囲の再確認が解決条件となる。

### B-8. C/Dへの引継ぎ契約

Cは元の判定・両ロック・対象を保持し、正式許可/事前保存の直前にcheckCurrentを呼ぶ。同じRegistryインスタンス（registryStore）と元Snapshotを使い、INITIALIZING保存のSAVED確認後だけCreationAuthority/Preparationへ進む。別対象/別取得ロック/解放後/証拠変更後に古い候補を流用しない。C自身の事前保存後は保存前のB観測を再利用せず、処理ID/対象/一時DBと成功した保存結果へ契約を接続する。Bは処理ID発行・正式保存・作成を行わない。

正常既存DBも登録/成功記録をCで完了し、正式READYと全通常操作のReadinessGuard、メモリ/永続FAILEDとS00の正式表示はDで接続する。準備状態・保存READY値・候補だけで本番503やrecoveryRequiredを解除しない。接続終了未確認時の元原因/ロック保持を継続する。STEP05-3の専用Java許可アダプタは既存基盤試験用として保持し、本番のフラグによる許可へ使わない。

### B-9. 完了判定

**Bは未完了。05-4-Cへの進行は不可。** 判定実装と最新担当68件は成功したが、全回帰に旧テスト契約との不整合1件が残る。既存期待を独断で緩和せず、S54B-R01の確認・整合と最終全回帰合格後に完了判定を更新する。C/D・正式保存/作成/READY・復旧には着手していない。この結果は問題報告を含むBの現時点の記録である。

### B-10. 承認済み契約の整合・最終検証・完了判定（2026-12-09）

**目的・範囲：** 中断していたBのS54B-R01解決、最終全回帰・Phase1単独検証、保全確認と報告を完了する。B-1～B-9の途中結果とAの原文を履歴として保持する。C/D・正式作成/保存/READY・復旧は未着手。

**実装・変更ファイル：** B-3の判定実装に追加変更なし。利用者の「ロック用領域だけを許す厳密確認へ更新する」という明示承認後、提示済みパッチがDatabasePreparationTestへ適用済みであることを照合した。対象1件はproductionCreatesOnlyRequiredLockAreaAndNeverDatabaseOrReadyへ改名し、2ディレクトリ＋隣接lockだけの完全一致、DB/管理記録/一時DB非作成、作成前snapshot(false,false)、AUTHORIZATION_REQUIRED、更新拒否、元の両ロック保持を確認する。既存26件を維持。今回更新したGit管理文書は本報告とphase2-current-status.md。削除・commit/push/reset・ステージ操作なし。

**受け入れ・原因と解決根拠：** 手順7の必要なロック用領域準備と、旧テストの起動後も領域全体不存在という期待が不整合だった。初回506件中の不合格1件として検出し、AGENTSに従い利用者へ具体案を提示、明示承認後に限定した契約へ整合した（approval-resolution.md・proposed-test-contract.patch）。S54B-01～14とB-4の判定担当範囲は最終全回帰で成功。元の76条件/207ケース・工程表を維持し、正式作成/保存/READY等を含む全体受け入れへ換算しない。

**最終検証・証拠：** 以下はすべてB証拠領域。Java/テストはfinal4開始時と終了後でhash一致、対象HEADは`2093c3c51c759079374eb5ccc9df878faf906586`＋B未コミット差分。

| 検証 | 今回の結果 | 証拠 |
|---|---|---|
| Maven offline clean verify | 2026-12-09 13:05:09完了、**21クラス510件成功、Failures/Errors/Skipped各0、BUILD SUCCESS、exit0、JAR生成成功** | final4-maven.log・final4-maven-exit.txt・final4-maven-summary.json、final4-full-tests.json・final4-full-totals.json・final4-full-reports/ |
| 既存回帰と担当範囲 | 旧20クラス442件の実行数を維持。B68、終了25、DB検証66、Registry37、OSロック10、実Web起動11等を含む | final4-full-tests.json・final4-full-totals.json。担当68件は全510件に内包 |
| Phase1単独 | 2026-12-09 13:06:52完了、Java21 -Xlint:all -Werrorと62＋7,778＋164＝**8,004項目成功、exit0** | phase1-final.log・phase1-final-exit.txt・phase1-final-summary.json。Maven後に単独実行 |
| 静的確認・保全 | 76条件/207ケースと工程表不変、承認パッチ完全一致、A原文prefix・実利用データ一致、diff --check成功 | final-checks.json・results-A-prefix-comparison.json・protection-comparison.txt・source-final4-before.json・source-final-tested.json |

Node（11:32頃）と変更本番クラスの厳格コンパイル（11:51頃）はB-5の再開前成功を保持し、今回再実行とは記録しない。以後Java実装・Node対象データの変更なし。final2は12:17:31頃にDatabaseVerifierTestへ進んだ後に中断していた。完了/終了コードは得られず、final2-maven.logとinterrupted-final2-reports/・interrupted-final2-summary.jsonを保存してからfinal4のcleanを実行した。中断した実行を成功へ置き換えていない。実行ポリシーによるスクリプト起動拒否は子PowerShellのExecutionPolicy Bypassで再実行し、OS全体の設定は変更していない。

final3は全21クラス510件が成功しJAR生成まで到達したが、記録用PowerShellがMockitoの既存stderr警告をNativeCommandErrorとして扱い、呼出し元exit1となった。Maven自身の終了コードと後半ログは取得できず、推定でexit0へ変更していない。final3-full-reports/・final3-full-totals.json・final3-capture-issue.mdに保全し、cmdのネイティブリダイレクトへ修正して同一ソースのfinal4で完了ログと終了コードを取得した。アプリ不具合・テスト不合格とは区別する。

**実利用データ保全・生成先：** B開始前/再開時/最終検証後でDBのhash・サイズ・mtime一致。DBは102400 bytes、mtime UTC 2026-11-26T07:29:41.1323964Z、SHA-256 A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE。DB副ファイル/DB lock、実利用homeの管理領域/Lifecycle lockは不存在、DDL2点・CSV不変。既存backup操作なし。検証スクリプト・専用Maven home・ログ・複製レポートはbuild/phase2-verification/step05-4-B/、Maven/JUnitのtmpはbuild/tmp/maven・build/tmp/junit、Phase1等は既存build/隔離領域、Maven/JARはtarget/。すべてGit除外の生成先で、プロジェクト外にアプリ固有ファイルを新設していない。MAVEN_OPTSは対象プロセスだけに設定して終了時復元した。

**未実施・申し送り：** Linux/他FS・配布先権限・native close/電源断/ストレージ故障、追加の実JAR HTTPスモーク、実ブラウザ・正式CI/配布/実機/実戦は未実施。最新状態4.2の担当/解決条件を維持する。CへはB-8の元の両ロック・対象・Registry/Snapshot/checkCurrentと、正式許可＋INITIALIZING保存成功前に作成しない契約を渡す。Cの保存後に保存前候補を流用しない。正式READY/S00/ReadinessGuardはD、復旧は05-5で検証する。

**完了判定：STEP05-4-Bは完了。** S54B-R01を解決し、最終全回帰・Phase1・保全確認が成功した。B-9の未完了判定を今回の最終判定で更新する。STEP05-4全体・MVPは未完了。Cは着手可能な次工程として残し、今回先行実装しない。
