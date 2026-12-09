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

## 作業C：正式DB作成・状態遷移・中断保護（2026-12-09）

### C-1. 目的・範囲

開始HEADは`91b6858a0de60e3a4d57a8ae090655d1ad44f802`（Bコミット）、作業ツリーclean。最新状態の旧基準表記と実際のHEADを区別し、B-10の最終合格・S54B-R01解決、05-3 C-13/R補修、A/B申し送り、AGENTS・要件/画面/設計12.2/12.3/14.3・関連ケースと現行実装を確認した。Bの作成候補判定に工程阻害事項はない。

Cは正式な内部利用準備と永続記録の整合を担当する。本番Java入口`ApplicationLifecycle.prepareInternalUsage()`を実装し、呼出側の試験許可を使わずB→A→Preparationを接続した。既存`start()`はBの観測を維持する。Spring起動からCを実行する接続と、S00/HTTPの正式READY・ReadinessGuardはDに引き継ぐ。Webの業務更新503・既存CSRF保護、復旧05-5・業務06以降の境界を維持した。

### C-2. 実装概要・正式作成条件と状態遷移

CreationAuthorityは元のB判定・Lifecycle/DBロック・正式対象・処理ID・一時パス・作成前snapshotへ束縛する。候補/設定フラグだけでは許可せず、開始直前のcheckCurrentとINITIALIZING保存のSAVED・保存内容再確認が成功した場合だけ正常復帰する。snapshot欠落/不一致、古い判定・対象出現・記録/残存証拠変化は拒否する。

Preparationの一時CREATE_NEW→同梱SQL/固定48枚マスタの同一TX→commit/接続終了確認→version1/8表/全整合性検証→Windows/JDK21/既定provider/NTFSの非置換公開→正式DB再検証を共用する。成功記録のSAVED・内容・固定証明の再確認後だけ内部READYとする。正常既存DBはBの全検証・同じ固定証明を再利用し、REGISTER_EXISTINGの成功Eventを保存する。現在DBの切替えは成功保存後、旧現在/過去利用パス・Eventは保持する。

| 内部実行状態 | 永続状態・結果との関係 |
|---|---|
| STARTING | B再照合と開始保存。開始失敗は一時/正式DB作成0 |
| INITIALIZING | INITIALIZINGの保存確認後だけ一時準備/公開 |
| VALIDATING | 一時/正式検証・既存証明再照合・成功記録保存。内部利用受付を停止中 |
| READY | DBと成功記録を確認済み。LifecycleはPREPARED_AWAITING_PERMISSION、Web解禁はD |
| FAILED | 同一プロセス内再実行/通常利用を拒否。永続状態がFAILEDとは限らない |

失敗時は工程、Request、PreparationのOutcome/published/connectionsClosed/Cause、各SaveResult、最後に確認したSnapshot、主原因/抑制例外を保持する。永続FAILEDは元の両ロックと今回の対象・記録・処理ID等が整合する場合だけ追記する。ロック競合・履歴不明・B拒否・外部変化では書かない。FAILED保存自体が失敗しても停止する。公開成否不明はUNCONFIRMEDを維持し、公開後失敗は正式DBを保全する。未確認closeは元原因・接続参照・一時/正式DB/Lifecycleロックを既存契約どおり保持する。自動再試行/修復/削除/変換/別DBフォールバック・recoveryRequired解除は追加していない。

### C-3. 変更ファイル・生成先

| ファイル | 内容 |
|---|---|
| src/main/java/jp/hanaawase/web/lifecycle/DatabaseUsagePreparation.java（新規） | 正式Authority、開始/成功/FAILED保存、既存採用、内部実行状態と診断 |
| 同ApplicationLifecycle.java | 本番Java実行入口、一度限りの実行/利用停止、終了drain、状態照会と現在の内部準備判定 |
| 同DatabasePreparation.java | 既存工程を通知するProgress境界。SQL/公開/終了処理は共用 |
| src/test/java/jp/hanaawase/web/lifecycle/DatabaseUsagePreparationTest.java・DatabaseUsageInterruptionTest.java（新規） | 正式Authority/Registryの結合、独立障害、実別JVM競合/強制終了 |
| phase2-design.md・phase2-test-cases.md | 12.2.1.3のC/D契約、S54C-01～09。元76条件/207ケースを維持 |
| phase2-step05-4-results.md・phase2-current-status.md | 本追記と最新状態更新 |

削除なし。既存テスト・DDL2点・固定CSV・8表・計算・UpdateCoordinator・HTTP入口は未変更。生成スクリプト/DB/home/tmp/ログ/報告複製は`build/phase2-verification/step05-4-C/`、Maven/JUnit一時領域は従来`build/tmp/`、Maven成果物/JARは`target/`。Phase1は既存`build/classes`・`build/test-classes`・`build/step5-*`等を使用する。Git除外する生成物と新規Java/文書を区別し、commit/push/reset・ステージ操作なし。

### C-4. 担当ケース・受け入れ対応

| ケース群 | Cで確認した部分 | 補足/テスト |
|---|---|---|
| P2-C40-01～03、44-01～03 | 本当の初回・明示作成・順序・途中拒否・対象遅着・作成1回 | S54C-01/03/04/07/08 |
| P2-C41-01/02、42-01 | 未登録DBの正式登録・同じ証明再利用・保存済みデータ不変・履歴追記 | S54C-02/06 |
| P2-C43-01/02、45-01、46-01、47-01/02/07 | 利用済み不在/不正/履歴不明の拒否、保存/公開失敗・中断時保全停止 | S54C-03～07 |
| P2-C55-02～04、56-01/02、58-01/02 | 元の両ロック、別JVM競合、取得失敗時記録非更新、強制終了後再取得 | S54C-04/07/08 |
| P2-C55-01、57-01～03、58-03 | 従来の実Web/CLI・表記差/読取り/別DB・案内の回帰 | 既存ProcessLocks/WebLifecycleProcessTest等を全回帰で維持 |
| P2-C63～69の基盤 | 状態照会と終了drain、recoveryRequired不解除 | S54C-09と既存更新/CSRF回帰 |

P2-C47-03～06/08/09の復旧コマンド・復旧後実画面、S00正式表示/HTTP READY・全通常操作の正式ガードは今回未実施。05-5、D、06～09/10の担当を維持し、Cの成功を76条件/207ケースの全体受け入れへ換算しない。

### C-5. 最終検証・証拠

証拠接頭辞は`build/phase2-verification/step05-4-C/`。対象は開始HEAD＋C差分。final開始時と終了後のsrc hash一致を確認した。

| 実施・完了時刻（JST） | 結果 | 証拠 |
|---|---|---|
| 担当target4：2026-12-09 14:03:55 | 2クラス49件成功、失敗/エラー/skip各0 | target4-maven.log・target4-summary.json・target4-reports/ |
| 最終Maven：2026-12-09 14:21:55 | offline clean verify、23クラス559件成功、失敗/エラー/skip各0、exit0、JAR生成成功。旧21クラス510件を維持 | final-maven.log・final-summary.json・final-tests.json・final-totals.json・final-reports/ |
| Phase1単独：2026-12-09 14:24:26 | Java21 -Xlint:all -Werror、62＋7,778＋164＝8,004項目成功、exit0。JUnit件数への二重加算なし | phase1-final.log・phase1-summary.json |
| Node：2026-12-09 14:06:45 | 隔離ミラーで48枚/264点・正常4/不正12/役41・スキーマ12成功、各exit0 | node-prepare/data/schema.log・node-summary.json・node-fixture/ |
| 静的・保全 | 既存テスト/76条件/207ケース・A/B原文prefix維持、実利用データ不変、JARに正式アダプタあり/試験workerなし、diff --check成功 | final-checks.json・source-final-before.json・protected-before/after.json・report-prefix-before.json |

実子JVMはstdout同期通知とstdinの障壁で停止させ、親が到達確認後に対象の子Processだけを強制終了した。START_RECORDED、TEMP_CREATED、SQL_INSERT、PUBLICATION、PUBLISHED_VALIDATION、SUCCESS_RECORD、READY_APPLIED（READY原本置換後・完了資料前）の7境界を確認。再起動と別未使用パス指定でも内部FAILED・作成/採用なし、正式/一時/副ファイル/管理資料のhash・サイズ・mtime一致。各`process/run-*/interruption-evidence.txt`と子stdout/stderrに処理ID/対象/一時パスを保存した。sleep時間差による成立ではない。

### C-6. 実利用データ保全

実DBは前後SHA-256 `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、mtime UTC `2026-11-26T07:29:41.1323964Z`で一致。DB副ファイル/DB lock、実利用homeの`.hanaawase`/Lifecycle lockは前後不存在。DDL2点・CSVもhash/サイズ/mtime不変、既存backup操作なし。検証は専用home/DB/tmpを使い、プロジェクト外にアプリ固有ファイルを新設していない。MAVEN_OPTSは子PowerShellプロセス内だけで設定/復元し、PC全体の環境設定を変更していない。

### C-7. 問題・未実施

途中検証は履歴として保持する。target1は新規テストのAssertJ API/型推論によるコンパイルエラー。target2は26件中1件失敗で、完了資料の作成後に例外を出す注入が「完了資料保存失敗」の欠落条件になっていなかった。失敗注入位置を完了資料作成前へ修正し、再起動FAILEDの期待を維持した。target3は35件中Failures5/Errors21で、実行中のソース編集に連動してtarget内クラスが更新され、既読クラスと後から読む匿名クラスが不整合となった（NoClassDefFound/NoSuchMethod等）。Java編集停止後のtarget4と、全ソースを再コンパイルしたfinalで解消を確認した。途中不合格を成功へ置き換えていない。

実施したWindows/JDK21/NTFSの担当範囲に重大な残存不具合・回帰不合格なし。Linux/他FS、実native close/ACL・電源断/ストレージ故障、配布/正式CI・実機/実戦・実ブラウザ目視は未実施。P2-V01～05の担当/解決条件を維持する。今回完成した業務画面はなく、既存実Web/HTTP回帰と実ブラウザ目視を区別する。

### C-8. 05-4-Dへの申し送り

設計12.2.1.3を接続契約とする。DはSpringの起動実行をC入口へ接続し、STARTING/INITIALIZING/VALIDATING/FAILEDの照会と正式READY/ReadinessGuardを実装する。`internalUsageStatus()`はC未実行ならnull、未到達のrequest/registry/preparation/各SaveResultもnullとなり得る。実行中のStatus取得はJava実行モニターやOSロックを待たず、起動を再実行しない。生の例外/パス/証明/保存資料をHTTPへ直接返さない。

内部Status.READYは実行完了の事実で、終了後にも残る。現在の内部準備判定は`internalUsageReady()`を使い、正式ガード・停止状態・recoveryRequiredと利用時の固定証明も確認する。成功保存だけ、永続READYだけ、B候補だけでは業務利用を許可しない。全業務は正式ガード＋既存withPreparedDatabase/Coordinatorへ接続し、終了drain・close未確認時の元原因/ロック保持を維持する。FAILED後に同じLifecycleを再開始する経路はない。復旧は05-5が元処理ID/残存資料を照合して実施する。

### C-9. 完了判定

**STEP05-4-Cは担当範囲を完了。05-4-Dへ進行可能。** 正式Authority/開始保存/DB準備/成功保存・既存登録・異常中断保全を実装し、最終全回帰・Phase1単独・Node・保全確認が成功した。STEP05-4全体・正式Web利用・MVPは未完了。本作業はCの結果報告で終了し、D・05-5・06以降へ着手していない。

## 作業D：S00・ReadinessGuard・Web統合（2026-12-09）

### D-1. 目的・開始時確認・範囲

開始HEADは`91b6858a0de60e3a4d57a8ae090655d1ad44f802`。Cの未コミット実装・検証・文書を保持して開始した。AGENTS/最新状態、起動・利用停止・保全要件、S00/エラー設計、設計12.2/12.3/14.3、関連ケース、A～C申し送り、05-2共通制御、05-3-Rの終了/スキーマ契約を確認した。A/B/Cは担当範囲を完了しており、既知の工程阻害事項はない。今回発見した終了未確認の保持不足はD-7で原因・補修・解決根拠を記録する。

A～Cの正式準備をWebへ接続し、正式READYとS00/通常操作の共通ガードを実装した。復旧05-5、配布等05-6、業務Controller/SQL06以降へは着手しない。READYでも未実装の業務更新は503、S01以降の業務画面は未提供のままとする。

### D-2. 実装概要・状態と処理の対応

WebConfigはDB処理を伴わずLifecycle Beanを生成し、HTTP待受け後のApplicationReadyEventで一つの管理ワーカーを開始する。ワーカー開始前にdrainのactiveスコープを予約し、Bの取得/検証・Cの作成/保存までを管理する。GETや再読込から開始せず、同時要求/イベント再通知で実行を重複させない。BをJavaモニターの外で実行し、既存検証中のS00照会・終了受付も待たせない。

ReadinessGuardはCの保存済み成功だけで許可せず、現在の内部利用条件、元の両OSロック、確定対象、固定証明の有効性、保存済みREADY/Registry/Snapshot/処理ID/対象、SAVED、停止/接続終了未確認の不在を再照合する。喪失/不一致はメモリFAILEDへ固定し、記録を推測で書き直したり同一LifecycleをREADYへ戻したりしない。

| Web状態 | 実行・利用制御・S00 |
|---|---|
| STARTING | Bの履歴/保存先/両ロック確認、Cの開始保存。S00/状態/CSS/固定エラー/手動照会だけ利用可 |
| INITIALIZING | INITIALIZING保存後の一時DB初期化/公開。初回と明示作成を区別し、通常GETはS00・正当CSRFのPOSTは503 |
| VALIDATING | Bの既存DB検証、Cの一時/正式検証・成功保存。通常GET/フォーム準備を許可しない |
| READY | 全検証・固定証明・成功記録等を確認済み。共通Guardから固定DBスコープを供給。未実装業務は成功扱いしない |
| FAILED | 6分類とStage/Reason/Kind/Cause/保存/公開/closeの原因を区別。保全・安全停止、同一プロセス内の再実行/復帰なし |
| STOPPING/CLOSED/CLOSE_UNCONFIRMED（資源管理） | 起動状態/永続状態と別に保持。受付停止→active処理/接続終了→DB→Lifecycle解放。未確認closeは元原因・参照・必要なロックをプロセス終了まで保持 |

永続状態はUNINITIALIZED/INITIALIZING/READY/FAILEDの既存4状態のみ。ロック取得失敗・記録異常等でメモリFAILEDになっても永続FAILEDを書かない。READY後の証明/記録喪失・終了未確認でも直前の永続READY等を保全し、失敗を理由に通常更新を再開しない。

S00は必要な確認対象・判明した処理番号をテキストエスケープして表示する。不正パスをロック競合と案内せず、Lifecycle/DB競合・権限・管理情報異常・中断・破損/非対応・検証不能を区別する。SQL・例外本文/スタック・一時パス・管理保存資料・操作トークンを渡さない。対象の選択前に停止した場合は保存先を推測しない。未提供の復旧実行ボタン/フォームはなく、手動の状態確認・保全・起動元での終了を案内する。自動poll/自動修復/削除/変換/別DBフォールバックは追加していない。

### D-3. 変更ファイル・配置

| ファイル群 | Dの変更 |
|---|---|
| web/lifecycle/ApplicationLifecycle.java・DatabaseUsagePreparation.java・DatabaseStartupDecision.java | 単一管理起動とdrain、非待機状態照会、正式利用の再照合、確認済みロックパスの表示接続 |
| web/lifecycle/ReadinessGuard.java・StartupView.java（新規） | 共通の正式許可と固定DBスコープ、読取り/更新準備の区別、S00の許可項目だけの表示モデル |
| web/config/WebConfig.java・SecurityConfig.java・ReadinessConfig.java（新規） | HTTP後の起動、正式Guard、CSRF前段403維持、通常GET誘導と未実装POST503。Productionの試験CreationAuthority Bean受付を除去 |
| web/controller/StartupController.java、templates/startup.html、static/css/common.css | 実状態と原因別案内、対象/処理番号の安全表示、手動リンクと状態色/文字・フォーカス・折返し |
| persistence/ValidatedDatabase.java・web/application/UpdateCoordinator.java | 終了未確認の元原因/状態保持。Coordinatorには公開済みrecoveryRequiredの純読取りだけを追加 |
| 新規ReadinessGuardTest・WebReadinessIntegrationTest・WebReadinessProcessTest | 正式条件、実HTTP/実Web/別JVM、障害/終了/強制終了・旧操作拒否 |
| 新規UnreadyLifecycleTestSupport、既存WebFoundation/InputToken/OperationSession/Phase1Connection/DatabaseUpdateMvc/WebLifecycleProcessの各Test | 旧工程の観測/未準備前提を専用fixtureで維持し、旧仮表示だけを正式S00契約へ整合。旧クラス件数を維持 |
| phase2-design.md・phase2-test-cases.md・本報告・phase2-current-status.md・README.txt | 12.2.1.4、S54D-01～10、D/総合判定と最新索引、通常開発起動と隔離検証の区別 |

パスは`src/main/java/jp/hanaawase/`・`src/main/resources/`・`src/test/java/jp/hanaawase/`配下。CのDatabasePreparation/SQL共用・固定資源・8表・得点計算を維持した。削除/commit/push/reset・ステージ操作なし。生成スクリプト、専用DB/home/tmp、各ログ・レポート・画像・再現Probeは`build/phase2-verification/step05-4-D/`、Maven/JARは`target/`、JUnit/Maven tmpとPhase1生成物は既存build隔離領域。Git管理するソース/文書と生成物を区別した。

### D-4. 受け入れ・ケース対応と共通制御

| ケース群 | Dの確認範囲 |
|---|---|
| P2-C38～40/41/44/47 | 正式初回/明示作成・既存/未登録登録・再起動、処理中S00、開始/公開/成功保存/close障害と保全停止（S54D-01～04/07） |
| P2-C43～47/58、S53-R03 | 利用済み/手動不在、破損/非対応/検証不能、管理異常/履歴不明/中断/FAILED、設定/アクセス/ロック原因の正式表示と非更新（S54D-03/04/06） |
| P2-C55～58 | Lifecycle→DB→Coordinator→SQLiteの順序、別JVM・CLI競合、別DB更新/真の読取り、終了drain・保持・実強制終了後再取得（S54D-06～08） |
| P2-C48/63～69 | CSRF前段403、正当CSRFでも未実装更新503、直接URL/フォーム発行のガード、所有・期限・NEW/EDIT・トークン・二重送信・操作結果/照会・旧boot拒否・recoveryRequired不解除（S54D-02/05と旧全回帰） |
| S53-R01/R02 | SQL/非SQL等の終了未確認25件、スキーマ/制約/マスタ/保存検証66件、今回の固定証明close補修（S54D-08） |

`withDatabase`は純読取り、`withUpdateDatabase`は更新フォーム等の準備/更新向けでrecoveryRequiredも確認する。コールバック内では既存Coordinatorが操作所有・期限・token/改訂等を引き続き検証し、受付～結果/draft反映をLifecycle利用スコープ内に置く。Guardだけで操作を許可せず、後続業務のGameService同一Connection/TX抽出は06～09へ維持する。純読取りと手動照会はrecoveryRequired中にも利用でき、状態変更・発行・期限延長・停止解除を行わない。

S01等の実業務・未実装更新成功を作っていないため、その画面/SQLを含むP2-C38～48/63～69の受け入れ全体は06～09/10へ残る。復旧コマンド・復元先登録・履歴照合は05-5、配布/CI/物理的通信遮断等は05-6/10の担当とする。

### D-5. 最終検証・証拠

対象は開始HEAD＋C/Dの未コミット差分。証拠接頭辞は`build/phase2-verification/step05-4-D/`。final開始/終了時のsrc hash一致と、旧23クラス559件の件数維持を照合した。

| 検証・完了時刻（JST） | 結果 | 証拠 |
|---|---|---|
| 担当/関連target2：2026-12-09 15:28:01 | 9クラス76件成功、失敗/エラー/skip各0。以後の追加3境界は最終全回帰で検証 | target2-maven.log・target2-summary.json・target2-reports/ |
| 最終Maven：2026-12-09 15:50:27 | offline clean verify、26クラス608件成功、失敗/エラー/skip各0・exit0・JAR生成成功。D担当49件（Guard18＋実Web24＋別JVM7）を含む | final-maven.log・final-summary.json・final-tests.json・final-totals.json・final-reports/ |
| Phase1単独：2026-12-09 15:52:44 | Java21 -Xlint:all -Werror、62＋7,778＋164＝8,004項目成功・exit0。JUnitへ二重加算しない | phase1-final.log・phase1-summary.json |
| Node：2026-12-09 15:39:14 | 隔離ミラーで48枚/264点・正常4/不正12/役41・スキーマ12成功・各exit0 | node-data.log・node-schema.log・node-summary.json・node-fixture/ |
| 終了未確認の元条件再現 | 修正前：physicalClose=trueでも不確実性消失・CLOSED/ロック解放。修正後：元原因/不確実性/両ロック保持・CLOSE_UNCONFIRMED、DB bytes不変 | CleanupUncertaintyProbe.java・cleanup-probe.ps1・cleanup-probe-before/fixed.log・cleanup-probe/ |
| 実ブラウザ：2026-12-09 15:58:37 | 36組合せ成功。chrome Chrome/158.0.8127.108、edge Edg/158.0.4370.61。9状態/原因×1280/768幅の実レンダリング・代表9画像の目視、手動リンク/Tab/Enter/フォーカス/44px/折返し/ローカル資源/GET非更新・自動pollなし | browser.log・browser-exit.txt・browser/results.json・browser/visual-inspection.json・browser/run-*/画像/リクエスト/子JVMログ |
| 最終静的/保全 | 76条件/207ケース・A/B/C報告原文prefix・ソース維持、実利用領域不変、diff --check成功。JARに正式Guardあり/試験Worker・fixtureなし | final-checks.json・git-checks.json・jar-files.txt・source-final-before.json・protected-before/after.json・report-prefix-before.json |

起動/停止/SQL中断はCountDownLatch・stdout通知・stdin指示で同期し、固定sleepだけで重要な競合点を成立させていない。実WebのSQL実行中強制終了後も、次回は中断を表示して作成/通常利用せず、DB・副ファイル・記録のhash/サイズ/mtimeを維持した。通常状態のテスト側HTTP待ちは状態を観測するためだけで、製品に自動pollを追加していない。

ブラウザは専用プロファイルのインストール済みChrome/Edgeのheadless実行とし、画像を目視確認した。READYは生成した実JAR、処理中/異常は実Springアプリの同期fixtureを使用する。JARのREADY確認後の検証プロセス終了は強制終了で、配布JARの全終了保証へ拡張しない。MockMvc/HTTPだけを実ブラウザ合格へ置き換えていない。GUI操作用ツール不在によりComputer Useを実行できず、既存のブラウザとDevToolsの専用検証を使用した。

### D-6. 実利用領域の保全

実DBは前後SHA-256 `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、mtime UTC `2026-11-26T07:29:41.1323964Z`で一致。DB副ファイル/DB lock、実利用homeの`.hanaawase`/Lifecycle lockは前後不存在。DDL2点/固定CSVのhash・サイズ・mtime不変、既存backup操作なし。Cの既存変更・A/B/C報告原文を保持した。専用JVM home/tmp・ブラウザprofile・DB・ログはプロジェクト内の隔離領域だけを使用し、PC全体の環境設定を変更していない。

### D-7. 問題・補修・未実施

**S54D-R01（P1・解決）：** 固定証明の`close()`が物理終了後に例外を返した場合、元の終了未確認を保持せず、後のclose成功でLifecycleがCLOSEDとなりOSロックを解放できる経路があった。旧ValidatedDatabaseを開始HEADから別出力へコンパイルした同一Probeで再現した。ValidatedDatabaseはclose失敗の元原因を保持し、後の成功で不確実性を消さない。Lifecycle/Guardも保持原因を取り込み、通常利用拒否とCLOSE_UNCONFIRMED/必要なロック保持を維持する。修正後Probeと実子JVMで後続close成功・元原因同一性・両ロック保持・実プロセス終了後の取得を確認し、既存S53-R01/R02の全回帰も成功した。Schema/DDL/計算は変更していない。

target1は76件中Failures10/Errors16。既存HTTP fixtureと本番のLifecycle Beanが重複し、起動失敗した。試験側のLifecycleを@Primaryで明示し、旧工程の観測・未準備前提を維持したところtarget2で76件成功。新しい正式Dの46件はtarget1でも成功していた。旧仮表示の文字列は正式な状態属性/原因表示へ整合し、READY禁止・CSRF・所有/期限/token・503・元ロック等の検証意図と旧クラス件数を維持した。試験fixtureの追加はsrc/testだけで、本番に試験許可スイッチを設けていない。

実施したWindows/JDK21/NTFSの基盤範囲に重大な残存不具合・回帰不合格なし。Linux/他FS、実native/ACL・電源断/ストレージ障害、配布先/正式CI・他PC/物理オフライン、GUIの実操作/200%ズーム・モバイル/実機/実戦は未実施。実headlessブラウザ画像の確認と区別し、P2-V01～05の担当/解決条件を維持する。未提供の復旧を実行可能と表示していない。

### D-8. 05-5以降への申し送り・安全な確認手順

05-5は、INITIALIZING/FAILED、履歴不明・破損/非対応管理情報、未完了intent/pending、公開成否不明/公開後検証/成功記録失敗、元の接続/プロセス終了未確認を区別して照合する。元対象/処理ID・一時DB/正式DB/副ファイル・保存前/予定/完了資料・ログを保持し、両OSロック・全検証・由来とデータ有無・履歴を確認して専用の明示復旧へ進める。単なる再読込・別DB指定・記録削除で復帰させない。記録保存の不確実性を原本だけで推測しない。今回の失敗/中断fixtureと各Probeは証拠としてbuild領域へ残す。

06～09は正式Guardと固定ValidatedDatabase、withUpdateDatabase内のCoordinator～同一Connection/TX～結果/draft反映を必須とする。操作セッション/未確定入力/tokenは再起動で復元しない。OSロックをCoordinatorの代わりにせず、GameService自己TXの外側ラップをしない。05-6は配布環境/JDK/provider/FS/権限・資源・CI・終了を再確認し、10で全76条件/207ケース・実機/実戦を受け入れる。

安全なS00確認は、Mavenビルド後にプロジェクトルートのPowerShellで次を実行する。`run-web-dev.ps1`はtmp等だけを隔離し、home/DBは通常設定なので、検証には下記の専用homeを明示する。DBは専用home内の既定パスへ作られ、実利用home/DBは使わない。

```powershell
$reviewRoot = Join-Path (Get-Location) ('build/phase2-verification/step05-4-D/manual-' + [Guid]::NewGuid().ToString('N'))
$reviewHome = Join-Path $reviewRoot 'home'
$reviewTemp = Join-Path $reviewRoot 'tmp'
New-Item -ItemType Directory -Force -Path $reviewHome,$reviewTemp | Out-Null
& java "-Duser.home=$reviewHome" "-Djava.io.tmpdir=$reviewTemp" "-Dorg.sqlite.tmpdir=$reviewTemp" -jar .\target\hanaawase-1.0.0.jar --server.port=8081 "--server.tomcat.basedir=$reviewTemp/tomcat"
```

S00は`http://127.0.0.1:8081/startup`。8081が使用中なら他プロセスを停止せず、利用可能な別ポートを明示する。状態確認リンクは読取りのみ。終了は起動したPowerShellのCtrl+Cとプロセス終了を確認し、ロックファイルを削除しない。今回の再現用fixture/プロファイルは使用済み資料として保全し、新しい確認には別の未使用隔離領域を使う。

### D-9. 完了判定・STEP05-4総合判定

| 判定対象 | 結果・根拠 |
|---|---|
| A：利用管理記録 | 完了。形式/厳密読取り・保存/失敗資料保全と正式起動の接続を回帰 |
| B：DB状態分類・起動判定 | 完了。6分類、候補と許可の区別、元ロック/対象/履歴/証明を再照合し、S00へ接続 |
| C：正式作成・状態遷移・中断保護 | 完了。INITIALIZING保存前のDB作成禁止・正式非置換公開・成功記録前の利用禁止、7中断境界を維持 |
| D：S00・ReadinessGuard・Web統合 | 完了。起動中HTTP・正式READY・共通ガード・原因別表示・終了drain・非再実行を確認 |
| 共通更新制御・OSロック・Phase1互換 | 完了（基盤）。旧559件とPhase1単独8,004項目、実Web/CLI・新Guard接続の回帰成功 |
| S53-R01/R02維持 | 完了。終了25件・Verifier66件と、今回の固定証明close補修/元条件再現で確認 |
| S53-R03の正式原因分類/表示 | 解決。不正パスとLifecycle/DB競合・アクセス等を区別し、誤った案内をしない |
| 既存DB・実利用領域保全/全回帰 | 成功。26クラス608件・Phase1・Node・実ブラウザ・保全/原文/ソース照合が成功 |
| 未解決/未実施 | 現工程の重大未解決/不合格なし。正式復旧05-5、配布/CI等05-6、業務/全体受け入れ06～10を別担当/条件として維持 |

**DおよびSTEP05-4は、承認済みWindows/JDK21/NTFSの基盤範囲で完了。STEP05-5へ進行可能。** 正式Web起動と異常時停止を完成させた。STEP05全体・未実装業務・MVP全体は未完了。05-5以降の実装は行わず、本総合結果報告で終了する。
