# Phase2 STEP05-3 実施結果

## 作業A：DBパス管理・共通ファイルロック（2026-12-08）

### 1. 目的・参照・範囲

共通パス解決、LifecycleProcessLock、DatabaseProcessLockと既存CLIへの接続を担当する。Web本体への起動終了接続、DB検証・初回準備、利用管理記録、正式READY/FAILED、復旧は未実装。STEP05-3-B/C・05-4以降へ着手していない。本番Web更新503、UpdateCoordinator、recoveryRequired停止を維持する。

AGENTS.md、開発方針と採用ルール、Phase1要件・機能仕様・ガイド、Phase2要件・画面・システム設計・テストケース、DB設計、STEP05-1/2実施結果（D-10/D-11/総合判定/R-3～5）、README、pom、build/run/developmentスクリプト、GitHub ActionsおよびMain/GameService/SqliteDatabase/WebApplication/WebConfig/SecurityConfig/JdbcUpdateTransactionと既存テストを参照した。重点は設計12.1.1とP2-C55～58。

### 2. 開始状態・基準検証

ブランチmain、HEAD `e862d5df9f6a15b0fece1fc5d5a60bc223b0bc98`。開始時の未コミット変更は前回レビューのphase2-step05-2-results.mdだけで、保持し今回編集していない。起動中のJavaはVS Code言語サーバーPID6036、対象JAR起動なし。利用者プロセスの停止なし。

既存ローカルMavenで `--batch-mode --no-transfer-progress -o -Dmaven.repo.local=build/ci-m2 clean verify`：258件、Failures/Errors/Skipped各0、BUILD SUCCESS。Phase1 `build.ps1 -Verify`：62＋7,778＋164＝8,004項目成功、exit0。前回実績との差異なし。基準ログは `build/phase2-verification/step05-3-A/baseline-maven.log`、`baseline-phase1.log`、クラス別集計は`baseline-tests.json`。

### 3. 設計未定義事項と合意

設計のtoRealPath＋隣接lockだけでは、ハードリンクが別ロックに分裂する問題を専用fixtureで再現した（HardLinkProbe.java、hardlink-probe.log）。sameFile=true、realPathsEqual=false、両sidecar同時取得=true。実データDBへのリンク作成なし。

利用者の追加指示により、ハードリンクDBをサポート対象外とし、リンク数1を確認できない既存DBは拒否する方針を採用した。設計12.1.1、テストP2-C57-01の追加境界、利用ガイドを整合させた。元のテスト期待値・IDを緩和せず、境界を追加した。

WindowsはOS標準の`SystemRoot/System32/fsutil.exe hardlink list <path>`をProcessBuilderの引数配列で実行。今回、通常権限の検証プロセスでNTFS上の正常1件・実ハードリンク2件の取得に成功した。標準JavaのWindows providerはunix:nlinkを提供しないこともprobeで確認。fsutilは5秒待機、1MiB出力上限、成功終了と認識可能な一覧を要求し、非0・起動不可・不明出力・空出力は拒否する。ASCIIの先頭区切り文字と行数だけを使い、日本語ファイル名の文字コードを同一性判定に使わない。

Linuxは既定providerの`Files.getAttribute(path,"unix:nlink")`を使用。providerが未対応なら停止する。Linux実行は今回未実施。新規ライブラリ/DLL/JNI/オンライン取得は追加していない。Windows配布時はOSコマンドの利用可否・権限・ファイルシステムを05-6で検証する必要がある。

調査資料：[Microsoft fsutil hardlink](https://learn.microsoft.com/en-us/windows-server/administration/windows-commands/fsutil-hardlink)、[OpenJDK 21u UnixFileAttributeViews](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/java.base/unix/classes/sun/nio/fs/UnixFileAttributeViews.java)（unix viewのnlinkをネイティブ属性から公開する実装を確認）。Linuxのunix:nlinkはJDK/provider依存のため、未対応時に1と推定する代替は設けていない。

### 4. パスとロックの契約

DatabasePaths.selectは明示指定→将来の管理記録から渡す現在DB→user.home/.hanaawase/data/hanaawase.db。空の上位設定でも下位へ切り替えない。管理記録の読取り自体は未実装。CLIは従来どおり明示DB必須。相対指定はJavaプロセス作業ディレクトリ基準、絶対化/normalize後に既存実体をtoRealPathで解決し、不在末尾は実在する最寄り親から連結する。パス解決だけでディレクトリ/DBを作らない。

既存DBは通常ファイル・リンク数1を検証。アクセス不能、破損リンク、ディレクトリ、曖昧なWindows名（ADS・予約デバイス・末尾空白/ドット）を拒否する。未存在は候補であり作成許可の意味ではない。DB別lock取得後にも再解決/リンク数を確認する。SqliteDatabaseと本番コンストラクタのJdbcUpdateTransactionは接続直前にも共通検査を使う。既存DBの構造/論理検証を追加していない。

Lifecycleはuser.home実体直下の固定`.hanaawase-lifecycle.lock`。DB選択/管理記録前に取得し、Web相当・将来専用コマンドで終了まで保持するAPI。`.hanaawase`を作らない。Databaseは実体DB隣の`<DB名>.lock`。DB親の準備は取得処理が行い、DB作成とは区別する。Web本体はまだこれらを自動取得しない。

FileChannel.tryLock/FileLockが別JVM排他を担う。同一JVMはチャネルを開く前の共通登録で重複拒否し、同じロックへの別チャネルcloseを避ける。待機キューなし。取得エラーではチャネルをclose、release失敗でもcloseを試み、close失敗も伝播する。ロックファイルは切詰め・削除・置換せず残して再利用する。既存ロックのリンクも実体解決し、ハードリンクを拒否、openはNOFOLLOW_LINKS。外部から保持中のリンク/ファイルを変更する操作を防ぐセキュリティ機構ではない。

取得順はLifecycle→Database→通常Web更新のUpdateCoordinator→SQLite。起動準備にはCoordinatorを不要に取得しない。終了はDB接続/処理終了後にDatabase→Lifecycle。部分取得後の起動中止はtry-with-resourcesで取得済みLifecycleを解放する。FAILED画面を維持する場合のLifecycle保持は作業C/05-4の責務。

### 5. CLI全アクション

| アクション | Java側ロック/接続 |
|---|---|
| init | Main.executeでDatabaseロック→既存initialize。新規限定を維持 |
| player-add / player-rename / player-disable | 同じ共通ロック内でGameService生成・前処理・更新・接続終了 |
| game-start / round-save / round-replace / round-delete / substitute | 同上。代打・復帰は既存substituteを使用 |
| players [all] / games / game / resume / round / summary / stats | Lifecycle/Databaseロックなし、SQLite mode=ro。不在DBを作らない |
| --help | DBアクセスなし |

Main.main→executeと直接JavaのMain.executeの双方をカバーし、run.ps1だけの排他ではない。通常CLIは管理記録を扱わずLifecycleを取得しない。ライブラリとしてGameService/SqliteDatabaseを直接使用する側は、Web Lifecycle等で外側のDatabaseロックを保持する契約であり、各TXで長期ロックを取り直さない。低水準APIそのものをWeb/CLI入口と混同しない。回戦削除のyes/no等の既存引数は維持する。

### 6. ファイル一覧・配置

| ファイル | 内容 |
|---|---|
| src/main/java/jp/hanaawase/lifecycle/DatabasePaths.java | 非作成の共通パス/リンク数検査 |
| 同LifecycleProcessLock.java・DatabaseProcessLock.java・ProcessFileLock.java | OS排他・資源管理 |
| src/main/java/jp/hanaawase/Main.java | 全9更新アクションを前処理前に共通ロックへ接続 |
| src/main/java/jp/hanaawase/persistence/SqliteDatabase.java | 共通パス/接続直前検査、mode=ro/rwで自動作成禁止 |
| src/main/java/jp/hanaawase/web/application/JdbcUpdateTransaction.java | 接続直前の共通パス/ハードリンク検査。結果分類は維持 |
| src/test/java/jp/hanaawase/web/lifecycle/ProcessLocksTest.java | パス・実ハードリンク・子JVM・CLI競合の試験 |
| phase2-design.md・phase2-test-cases.md・phase1-guide.md・README.txt | 合意済みハードリンク方針、対応境界と外部変更禁止・最新結果の案内 |
| phase2-step05-3-results.md | 本記録 |

削除なし。依存・pom・CI・起動スクリプト・DDL・マスタの変更なし。新規JUnitはwebテスト配下に置き、Phase1単独javacへJUnit依存を入れない。生成物はbuild/phase2-verification/step05-3-Aと既存build/target配下。子JVMは各run内home/tmp/sqlite tmpを明示指定。既存回帰の隔離home/tmpは従来設定を維持。OS/JVM/Windows全体の環境変数変更なし。

### 7. ケース・別JVMテスト

ProcessLocksTest（jp.hanaawase.web.lifecycle）は当初のパラメータを含め9実行、Failures/Errors/Skipped=0。`locks-retest.log`で単独clean test成功。その後、空user.home拒否とreadOnlyConnectionCannotWriteOrCreateSidecar（mode=roでSQL書込み拒否・副lock非生成）を追加し、最終版は10実行とした。

| ケース | メソッド | 今回の基盤結果 |
|---|---|---|
| P2-C57-01 | pathsPriorityCandidatesAndAliases | 優先順位・空/不正・不在候補・相対/絶対・dot/dotdot・大小文字/区切り・日本語/空白を確認 |
| P2-C57-01追加境界 | hardLinkedDbAndLockAreRejectedFromBothNames | 専用DBの実ハードリンク、元/別名の双方、共通管理とCLIの拒否。ロック自体の実ハードリンクも拒否 |
| P2-C57-01 | linkedDirectoryResolvesExistingAndMissingDb | Windows実ジャンクションの既存/不在候補と同一DB競合。Linuxではsymlink分岐（未実行） |
| P2-C55-02/04・58-01/02 | sameJvmContentionAndPartialAcquisitionRelease | 同一JVMの二重取得拒否、Lifecycle取得後DB失敗で先行資源解放 |
| P2-C55-03・56-01/02・57-02 | separateJvmLifetimeAndResidualFiles [normal/exception/force] | READY通知後の競合、別DB Web拒否・通常CLI許可・同DB読取り許可、正常/例外/強制終了後に残存ファイルを削除せず再取得 |
| P2-C55-01/02・58-01 | everyCliUpdateRejectedBeforeWorkAndNoDelayedExecution | Web相当子JVM保持中に9更新を直接Java子JVMで全拒否、DBバイト列不変・journalなし。解放後新しいplayer-add成功、CLI相当先行→Web拒否/終了後取得 |
| P2-C57-03・58-02、リンク数取得不能境界 | readonlyMissingNeverCreatesDbOrLocksAndUnavailableCounterRejects | 不在読取りでDB/lock非生成、Windows子プロセス環境内だけfsutil取得先を不能にして更新拒否・DB不変 |

準備完了はstdout READYと親の読取りFutureで同期、終了はstdin通知/プロセス終了待ち。sleep差で競合を作らない。強制終了は親が起動した専用workerだけ。Web/復旧相当は本番HTTP endpointではなくテストWorkerであり、実Lifecycle/専用復旧コマンドの受け入れ全体合格ではない。

初回の追加テスト実行ではコンパイル途中のクラス/異なるpackage名の生成物が混在し、18実行/Errors9となった（locks-test.log）。テストのpackageと配置を整合し、Maven同士を重ねずcleanから再実行して9件全成功。失敗した記録は削除しない。

最終確認で資源解放失敗の経路も見直し、release/close失敗を保存し、チャネルが開いたままならJVM内の予約を解除しない実装とした。これと読取り専用試験追加のため全回帰を再実行（final2-*）。Windowsの非昇格確認は`admin-token.txt`のFalseで記録した。

さらにfsutilのバイト出力を行に分ける箇所はCR/LFだけを使い、Unicodeの汎用改行判定がファイル名のバイト列を分断しないようにした。日本語fixtureを拡充し、最終ソースの再実行証拠はfinal3-*とする。

### 8. 最終回帰・保護・未実施

最終回帰は下表のとおり。基盤成功と207設計ケース全体の成功は区別する。特にP2-C55～58の実Web起動終了、正式初期化/復旧、管理記録更新は後続工程で検証する。

| 検証 | 最終結果・証拠 |
|---|---|
| ローカルMaven offline clean verify | **268件、Failures0、Errors0、Skipped0、BUILD SUCCESS**。final3-maven.log、final-tests.json、target/surefire-reports |
| Phase1 build.ps1 -Verify | **62＋7,778＋164＝8,004成功、exit0**。final3-phase1.log。CLIの従来成功系・計算・入力検証を維持 |
| 既存Nodeデータ検証 | 48枚・264点、正常4、不正12、役41成功。final-node-data.log |
| 既存Nodeスキーマ検証 | 12項目成功、実DBは読取り、更新はメモリ内。final-node-schema.log |
| STEP05-1 | WebFoundationTest10＋WebConfigTest1成功。実HTTPのS00、CSRF、セッション、Host/Origin/loopback、正当CSRFでも本番更新503を維持。実ブラウザ試験とは区別 |
| STEP05-2 | A108、B32、C49、D58成功。UNKNOWN/記録失敗/反映失敗時の停止・期限/所有非移譲、HTML失敗の分離を維持 |
| Git | diff --check成功（既存LF→CRLF予告のみ）。commit/push/reset/cleanなし |

クラス別内訳（すべてFailures/Errors/Skipped=0）：Phase1RegressionTest3、Phase1ConnectionTest3、Phase1CandidateExchangeTest102、UpdateCoordinatorTest31、OperationSessionHttpTest1、RoundDraftServiceTest48、InputTokenHttpTest1、DatabaseUpdateTest54、DatabaseUpdateMvcTest4、WebFoundationTest10、WebConfigTest1、ProcessLocksTest10。旧258からの増分は作業Aの10件のみ。ブリッジ3件内の8,004検証をJUnit総数へ二重加算しない。

保護対象の作業前後は`protected-before.json`/`protected-after.json`が完全一致、`protection-comparison.txt`はMATCH。実DBのSHA-256は前後とも `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、更新UTC `2026-11-26T07:29:41.1323964Z`。journal/WAL/SHMは前後不存在。hanafuda_cards.sql、db/migrations/001_add_game_tables.sql、hanafuda_cards.csvのハッシュ・サイズ・更新日時も不変。実利用user.homeの`.hanaawase`と`.hanaawase-lifecycle.lock`は前後とも不存在（今回は開始時も記録）。実データDBはリンク作成試験に使用せず、更新・初期化なし。

今回の実行環境はWindows。Ubuntu/Linux実行、Windowsのファイルsymlink作成（実ジャンクションは実施）、任意のreparse/network FS、ACLアクセス拒否の実機再現、FileChannel release/closeのI/O障害注入、fsutil不明出力/時間切れの注入、実ブラウザ確認は未実施。これらの全条件をテスト済みとしない。fsutil起動不能は実子JVMで検証、その他の取得不能も実装は拒否側。Ubuntu CIはWindows専用コマンドを実行しない分岐で、依存/CI変更なし。ただし実CI成功は今回確認していない。

外部SQLiteツールは独自OSロックに従うとは限らない。利用ガイドへDB/親/lockの稼働中外部変更をサポート対象外と明記した。ハードリンク完全対応・外部ファイル置換との競争を防ぐ複雑な機構は実装していない。

### 9. B・C以降への申し送り

B：検証済み正規化パスをDB構造/論理検証へ渡し、接続前とDBロック後の共通検査を省略しない。リンク数取得失敗と不存在を混同しない。低水準接続を呼ぶ際の外側ロック保持は呼出側責務。

C：Lifecycle取得→作成前状態記憶/DB選択→必要な親準備→Database取得/再確認→検証/準備、終了時逆順をWeb本体へ接続する。selectのregistered値を供給する管理記録処理は05-4。現在の更新503をAだけで解除しない。READYでrecoveryRequiredを解除しない。

05-6：Windows fsutil利用可否・権限・NTFS/非対応FS・JAR/オフライン環境、Linux unix:nlinkと子JVM起動/終了を正式配布/CIで確認する。新規依存不要という判断と、OSコマンド要件が残ることを区別する。

### 10. 作業Aの完了判定

**作業Aの実装・Windowsでの基盤検証は完了。** DBパス解決/正規化、両OSロック、Java CLI全更新の接続、真の読取り専用、別JVM/正常・例外・強制終了、取得失敗時のDB非更新、従来回帰、実DB/実利用領域保護、本番503維持を確認した。ハードリンク方針の未定義事項は利用者合意に基づく設計/ケース/実装の更新で解消した。

残存不合格はない。ただし上記未実施項目を合格へ置き換えず、Windowsでの確認をUbuntu/全OSの確認へ拡張しない。P2-C55～58全体の正式受け入れ、STEP05-3全体の完了、業務Web解禁は判定対象外。B・Cには着手せず、以上で作業Aを終了する。

## 作業B：既存DB検証・安全な接続基盤（2026-12-08）

### B-1. 参照・開始状態・基準

AGENTS.md、開発方針と採用ルール、Phase1要件/機能仕様/scoring-design/利用ガイド、Phase2要件/画面/設計/ケース、DB設計、DDL2件とCSV、STEP05-1/2結果（D-10/D-11/R-3～5）、上記作業A、README、既存Java接続・計算・テストを照合した。特に設計12.1.1/12.3、DB設計9章、P2-C41/45/46を参照。

開始時HEADはe862d5df9f6a15b0fece1fc5d5a60bc223b0bc98、main。作業A等の既存差分を保持した。調査中にHEADが5e7c284003a0d7ed313b5978f32205446d931bf5（phase2_Step05-3A）になったことを観測した。本作業からcommit等を実行しておらず、巻戻していない。作業A本文は追記前のバイト長/hashを記録し、最後に元部分の一致を確認する。

生成先の基準は `build/phase2-verification/step05-3-B/`（以下B証拠領域）。開始前の実DB・副ファイル・DDL・CSV・実利用管理領域/固定Lifecycleロックはprotected-before.jsonへ保存。起動中Javaは既存VS Code言語サーバーのみ、利用者プロセスを停止していない。

基準のoffline Maven clean verifyは**268件、Failures/Errors/Skipped各0、BUILD SUCCESS**（baseline-maven.log）。build.ps1 -Verifyは**62＋7,778＋164＝8,004成功、exit0**（baseline-phase1.log）。作業Aから件数差なし。

### B-2. 構成と検証順序

DatabaseVerifierは信頼済みの既存SQL文字列2件とCsvCardMasterReaderが読み込んだ固定CardMasterから構築する。参照スキーマはメモリ内だけに構築し、対象DBへDDL/試験INSERTを行わない。対象DB自身を期待値に使わない。実行時の作業ディレクトリから自動で参照を選ぶAPIや本番起動接続は追加しない。

検証順：両OSロック健全性→共通パス再確認→存在/ファイル属性/SQLiteヘッダー→journal保全条件→固定ファイル識別→mode=ro接続・実接続先照合→BEGIN→user_version→スキーマ→foreign_key_check→固定48枚→integrity_check→DDL由来CHECK/NOT NULL走査→全試合/全回戦の既存検算→識別再確認→COMMIT→接続close→再確認→成功証明。途中拒否/失敗は読取りTXをROLLBACKし、接続終了前に成功を返さない。

### B-3. 判定と保全方針

ResultはVALID/INVALID/UNVERIFIABLEを分ける。CauseはNONE、LOCK_REQUIRED、INVALID_PATH、MISSING、INVALID_FORMAT、ACCESS_UNAVAILABLE、VERSION_MISMATCH、SCHEMA_MISMATCH、CORRUPTION、FOREIGN_KEY_VIOLATION、MASTER_MISMATCH、LOGICAL_INCONSISTENCY、TEMPORARY_ACCESS、JOURNAL_STATE、UNVERIFIABLE。失敗結果に検証証明を付けず、SQL例外・SQL文・スタックを結果へ含めない。正式S00状態/永続FAILEDとは別の内部原因である。不正パス/ディレクトリ等は作業Aの取得前段でも拒否する。

非対応版0/2等は書換え・変換しない。DB不存在で空DBを作らず、異常時に新規DB・別DBへ切り替えない。VACUUM/REINDEX/レコード削除等の自動修復なし。FK有効化と既存FK違反検査は独立して実施する。

利用者の確認を得て、等価DDLはPRAGMA照合＋SQLトークン照合とした。空白/改行/コメント、識別子引用、キーワード大小文字は許容し、リテラルは保持。式並替え等、確認不能な差はUNVERIFIABLE/SCHEMA_MISMATCHで保全停止する。任意の意味等価SQLを判定する機能は追加しない。

同じく利用者確認により、WALヘッダー/非空journal等の非更新性を保証できない状態は接続前にUNVERIFIABLE/JOURNAL_STATEで止める。mode=roでもWAL/SHMへ影響する可能性を前提とし、immutableでWALを無視したり、rw接続・チェックポイント・モード変更で復旧しない。[SQLiteの読取り専用WAL](https://www.sqlite.org/wal.html#read_only_databases)を参照。WAL状態を破損と断定しない。

### B-4. DB設計・DDLとの対応一覧

| テーブル・列数 | 既存DDLから照合する主な条件（独自制約追加なし） |
|---|---|
| cards・6 | 固定ID PK/明示NOT NULL、ID1～48、月1～12、名前非空、4種、種別と点数対応、image_path |
| players・4 | INTEGER PK、名前trim長1～255、created_at NOT NULL/strftime既定値、is_active既定1・0/1 |
| games・4 | INTEGER PK、total_rounds既定12・3/6/9/12、status既定IN_PROGRESS・2分類、started_at既定UTC |
| game_players・4 | 複合PK(game,player)、UNIQUE(game,player,seat)、seat1/2/3、固定名長、game/player FK・RESTRICT |
| rounds・2 | 複合PK(game,round)、round整数1～12、game FK・RESTRICT |
| round_results・7 | 複合PK、回戦内seat UNIQUE、seat1/2/3、札点整数0～264、役点整数非負、得点整数、round CASCADE FK・所属3列RESTRICT FK |
| captured_cards・4 | 複合PK(game,round,card)、cards RESTRICT FK、結果CASCADE FK |
| round_yaku_results・7 | 複合PK(game,round,player,code)、code/name trim非空、役点20/30/40/60/200、適用0/1、結果CASCADE FK |

合計8テーブル/38列、FK8組、明示索引7本。索引はidx_game_players_player、idx_games_started（DESC順含む）、idx_round_results_player、idx_round_results_membership、idx_captured_cards_result、idx_captured_cards_card、idx_round_yaku_results_player。自動PK/UNIQUE索引もindex_list/index_xinfoで比較する。

table_xinfoは列数/型/NULL/PK/default/hidden、foreign_key_listは複合列/更新削除規則、index_xinfoは列順/DESC/照合順序等を確認。sqlite_schemaのアプリ構造を列挙し、未知のテーブル/索引/トリガー/ビューを受け入れない。SQLite内部構造とアプリ8テーブルは区別する。CHECK/NOT NULLのデータ走査も基準DDLから導出し、同じ制約を手書きで重複定義しない。

### B-5. マスタと保存済みデータ

CardMasterの固定ID・月・種・点・画像パス・48枚/各月4枚/種別枚数5・9・10・24/総点264を再利用し、CSV由来の全Card比較で名前を含む全6属性も照合する。総点/件数が同じでもID対応・名前等が違えば拒否。札の正規化・同等IDへの置換なし。

GameService.verifyStoredDataは既存summary/roundのConnection内処理を読み取り用に再利用して全試合/全保存回戦を走査する。FK/DDL由来データ検査と組み合わせ、全所属枠・予定回戦数・範囲/欠番/状態、3人/48枚、個人別札点/役点/得点、全成立役/名称/点/適用を確認する。0合計だけの検算ではなく、総和0を維持した得点改ざんも拒否する。保存得点は64bitのまま比較し、マスタ整数は数値のまま整数性と範囲を確認してからJava intへ渡す。桁あふれ/小数を切り捨てて正常値へ見せない。累計・順位・平均・親は保存列を増やさず、既存の算出責務を維持。月別奇数を含むPhase1の正当な配分を拒否しない。

### B-6. 接続・ロック・検証証明

ExistingDatabaseConnectionsは正規化した既存ファイルへのmode=ro/rwを分け、foreign_keys=ON確認・busy_timeout=5000を共通化。PRAGMA database_listのmain実体と指定した固定パスの一致も確認する。初期化権限は追加せず、既存CLI initの明示CREATE_NEW後の利用は維持する。検証時は両OSロックを保持し、処理/接続を終了してから呼出側が逆順に解放する。

ValidatedDatabaseは固定パス・ファイル識別子・元の両OSロックに結び付く。元ロックの解放後、再取得後、ファイル置換後も旧証明を無条件再利用できない。Java fileKeyが取れないWindowsでは既存OS標準fsutilのfile queryfileidとFileStoreを使用し、取得不能は拒否する。新規依存なし。非昇格トークン（admin-token.txt=False）で取得できたが、別PC/FSでの可否は別途確認する。資料：[Microsoft fsutil file](https://learn.microsoft.com/en-us/windows-server/administration/windows-commands/fsutil-file)。LinuxはJava fileKeyを使い、今回実行は未確認。

GameService(ValidatedDatabase)、SqliteDatabase(ValidatedDatabase)、JdbcUpdateTransaction(control,ValidatedDatabase)へ渡せる。証明はREADYや更新許可を意味せず、HTTP値で接続先を上書きする引数はない。既存PathコンストラクタはCLI/低水準/既存テスト用の互換経路として維持し、Web Lifecycleは後続で証明付き経路を利用する。業務更新のConnection処理抽出はSTEP06～09へ残す。

接続準備の失敗後にcloseも確認できない場合は専用SQLExceptionを伝播し、JdbcUpdateTransactionはBEGIN前でもUNKNOWNとして共通停止へ接続する。既存Dの「例外だけでrollback推定しない」契約を維持した。

### B-7. 追加・変更ファイル

| ファイル | 区分・用途 |
|---|---|
| persistence/DatabaseVerifier.java | 新規・全体検証/原因分類/成功証明発行 |
| persistence/DatabaseSchema.java | 新規・基準SQLからの構造/定義/データ条件導出 |
| persistence/ExistingDatabaseConnections.java | 新規・既存限定接続/設定/実接続先検査/終了不明の伝播 |
| persistence/ValidatedDatabase.java | 新規・固定DB/元ロックスコープの証明 |
| lifecycle/DatabasePaths.java | ファイル識別子と既存fsutil実行基盤の共用 |
| lifecycle/ProcessFileLock.java・両公開Lock | 元のOSロック保持確認。排他方式自体は維持 |
| persistence/GameService.java | Connection内の既存参照検算を共用・証明付きコンストラクタ・保存点の64bit照合。業務TXの大規模再構成なし |
| persistence/SqliteDatabase.java | 接続設定共通化・証明付き経路・マスタ整数の小数/範囲検査。既存TXとCLI init維持 |
| web/application/JdbcUpdateTransaction.java | 証明付き経路・接続終了不明時のUNKNOWN保護 |
| web/lifecycle/DatabaseVerifierTest.java・ExistingDatabaseConnectionsTest.java | 新規・独立変異/非更新/接続保護 |
| web/application/ValidatedDatabaseUpdateTest.java | 新規・既存更新制御への実接続/再送/ロック終了後拒否 |
| web/application/DatabaseUpdateTest.java | 既存テストを残して接続準備close不明の1件を追加 |
| phase2-design.md・phase2-test-cases.md・README.txt・本記録 | 確認済み方針・ケース境界・案内/結果 |

Javaパスはsrc/main/java/jp/hanaawase/、テストはsrc/test/java/jp/hanaawase/配下。削除なし。DDL/CSV/採用ルール/依存版/pom/CIは変更なし。A本文は変更せず本章のみ追記。

### B-8. ケース・メソッド対応と結果

| ケース/基盤 | 主なクラス・メソッド | 検証内容 |
|---|---|---|
| P2-C41-01/02 | DatabaseVerifierTest.emptyPlayersProgressCompleteEditedDeletedSubstitutedReturnedAndOddMonthlyAreValid | 空DB/人物/進行中/完了/修正/削除/代打/復帰、月別奇数、検証前後の全表論理内容/本体・副ファイル比較 |
| P2-C45-01・46-01 | fileAndVersionFailuresNeverRepairOrCreate | 不在/0バイト/形式不正/ページ破損/版0・2を独立拒否、元状態保全 |
| P2-C46-01/02 | eachSchemaMutationIsIndependentlyRejected | 表/列/型/NULL/PK/FK/UNIQUE/CHECK/default/index/未知triggerの各独立変異 |
| 同 | harmlessDdlSpellingAllowedUnprovedEquivalentCheckStops | 無関係な表記差許容、式並替えは検証不能 |
| 同 | everyMasterAttributeAndSameTotalContentMismatchIsRejected | 47/49枚・ID対応/月/種/点/名/画像、同件数同点の差 |
| 同 | eachLogicalMutationIsIndependentlyRejected | 個人得点/0総和改ざん/札点/役点/役名/適用/不足役・札・結果/再割当/状態/範囲/枠/CHECK/NULLの独立変異 |
| 同 | fkEnforcementDiffersFromPersistedFkViolations | FK有効化と保存済みFK違反の区別 |
| 保全境界 | walAndJournalStopBeforeOpeningAndPreserveSidecars | WALヘッダー、実WAL/SHM、journalの保全停止 |
| 接続境界 | transientSqliteLockIsNotCorruptionAndReleasesReadResources | 実SQLite排他は一時障害、解放後に新規検証成功 |
| 証明境界 | evidenceBoundToOriginalLockAndFileNotReadyOrAnotherPath | 元ロック終了/再取得/置換後の旧証明拒否、読取りSQL更新拒否 |
| 接続境界 | ExistingDatabaseConnectionsTest全2件 | ro/rw不在非生成、FK/timeout、空白/日本語/#/%の実接続、SQL書込み拒否・rollback・close |
| 既存D接続 | ValidatedDatabaseUpdateTest | 証明付き実更新COMMITTED、同一再送で実行1回、ロック解放後は実行前拒否 |
| 既存D停止 | DatabaseUpdateTest.connectionFactoryCleanupUnconfirmedStopsBeforeAnyWork | 接続準備close不明をUNKNOWN/全更新停止、work0回 |

P2-C41/45/46のS00正式状態、既存利用登録、create指定拒否UI、repair-registryの正式登録/復旧までの全手順は後続工程。上記の基盤成功を受け入れ条件全体の成功と数えない。

### B-9. 非更新・環境・生成物

正常fixtureは全表の論理内容とファイル本体を比較し、不正fixtureは検証直前/直後の本体・journal/WAL/SHMの存在/サイズ/更新日時/SHA-256を比較する。OSロック取得自体が作るsidecar .lockと、検証によるDB副ファイル変更は区別する。WALは実writerを静止して比較し、検証後にwriterを閉じる際の正規のSQLite処理と混同しない。

新規fixture/変異SQL/ログはB証拠領域、既存回帰は従来build配下、Surefire/JVM/SQLite一時領域は従来build/tmp設定。新規子JVM/本番HTTPテスト口なし。既存Aの子JVMも従来の隔離home/tmpを維持。実利用user.homeを試験用に使わず、Windows全体の環境変更なし。失敗fixture・用途不明ファイルを削除していない。

### B-10. 開発中に検出・解消した点

初期の接続試験でWindowsに使えない`?`をfixture名へ入れた誤りと、検証クラス追加途中の構文誤りを修正した。期待値を緩和せず、失敗ログも保持。Windows fileKey取得不能で正常DBを検証不能にしていた点はOS file ID取得で対応した（取得不能なら引き続き拒否）。

UNIQUE削除をsqlite_schema編集だけで作ると古い自動索引が残り、構造変異に物理破損が混在した。テスト専用SQLから当該UNIQUEだけを除いた新規fixtureへ修正して、独立したスキーマ不一致を検証した。

is_active=2を含む専用DBで、read-only integrity_checkがokを返す実測があった（check-inspect.mjs）。そのため物理検査だけに依存せず、既存DDLから導いたCHECK/NOT NULLの読取り走査を追加した。実DB/本番設定は緩和せず、テスト期待値を変更して不正データを正常扱いしていない。native close障害そのものではなく終了不明の分類注入で共通停止を検証した。

追加境界レビューで、getIntによる読取りでは正常値＋2^32の保存得点が同じint値に見えること、およびマスタ数値を整数へ切り捨てる余地を確認した。保存点の読取りをlongへ補強し、マスタはJDBCの数値を直接検査して整数性/範囲を確認する。SQLiteのREALの文字列化で小数差を隠さないようにし、月1.5・1.0000000000000002、マスタ点/役点/回戦得点＋2^32を独立fixtureで拒否する。新たな得点式/DB制約は追加せず、既存の値の照合を正確にした。これら追加5件を含む最終証拠をfinal4-*へ保存する。

### B-11. 回帰・保護対象の最終集計

| 検証 | 最終結果・B証拠領域のファイル |
|---|---|
| ローカルMaven offline clean verify | **323件、Failures0、Errors0、Skipped0、BUILD SUCCESS**。final4-maven.log、final-tests.json、target/surefire-reports |
| build.ps1 -Verify | **62＋7,778＋164＝8,004成功、exit0**。final4-phase1.log |
| Nodeデータ | 48枚/264点、正常4、不正12、役41成功、exit0。final-node-data.log、node-exits.txt |
| Nodeスキーマ | 12項目成功、exit0。final-node-schema.log。実DBは読取り、更新はメモリ内 |
| CLI起動スクリプト | run.ps1 -Developmentで専用cli-wrapper-final.dbをinit/players、両exit0・空配列。final-cli-init.log/final-cli-players.log/final-cli-exits.txt |
| STEP05-1 | WebFoundationTest10＋WebConfigTest1成功。S00未準備、正当CSRFでも本番更新503、HTTPセッション/CSRF/共通エラー/loopbackを維持。実ブラウザ確認とは区別 |
| STEP05-2・作業A | 旧258件＋作業Aの10件を維持。UNKNOWN/recoveryRequired停止、パス/両ロック/CLI競合を含め成功 |
| Git | diff --check成功。既存LF→CRLF予告のみ。commit/push/reset等は行っていない |

基準268件からの増分は**55件**（DatabaseVerifierTest51、ExistingDatabaseConnectionsTest2、ValidatedDatabaseUpdateTest1、既存DatabaseUpdateTestへの終了不明1）。既存テストの削除・無効化なし。ブリッジ3件の内部8,004項目をJUnit総数へ二重加算しない。

クラス別（全てFailures/Errors/Skipped=0）：DatabaseUpdateMvcTest4、DatabaseUpdateTest55、RoundDraftServiceTest48、UpdateCoordinatorTest31、ValidatedDatabaseUpdateTest1、WebConfigTest1、InputTokenHttpTest1、DatabaseVerifierTest51、ExistingDatabaseConnectionsTest2、ProcessLocksTest10、OperationSessionHttpTest1、Phase1CandidateExchangeTest102、Phase1ConnectionTest3、Phase1RegressionTest3、WebFoundationTest10。

CLIラッパーのJVMにもB証拠領域のcli-homeを渡すため、起動したPowerShellプロセス内だけJAVA_TOOL_OPTIONSへuser.homeを追加し、finallyで元に戻した。PC全体の設定は変更していない。Nodeのexperimental警告とCLIの既存SLF4J NOP警告は残るが終了コード/検証は成功。途中のfinal/final2-*は318件、final3-*は322件成功の記録として保持し、最終ソースは小数/桁あふれの追加5件を含むfinal4-*で検証した。

protected-before.json/after.jsonは完全一致、protection-comparison.txtはMATCH。実DB SHA-256は前後とも `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、更新UTC `2026-11-26T07:29:41.1323964Z`。journal/WAL/SHMは不存在。hanafuda_cards.sql・001_add_game_tables.sql・hanafuda_cards.csvもhash/サイズ/更新日時不変。実利用user.homeの管理領域`.hanaawase`と固定Lifecycleロックは前後不存在。実データDBへの更新・異常注入・ロック取得試験は行っていない。

作業Aの追記前バイト列（保存した長さの接頭部分）のSHA-256も完全一致（results-A-comparison.txt）。作業A記録は保持した。

### B-12. 未実施・実施不能・担当範囲

Windows上で実施。Ubuntu/Linux実行・既存CI実行結果、ACL読取り拒否の実機再現、任意のFS/provider、native closeの実障害、実ブラウザ表示/性能、配布JAR/新規clone/オフライン配布は未実施。Windowsのfsutil利用可否は今回のPCでの実測と配布先の保証を区別する。物理/論理破損の全バイト変異を網羅したとはしない。

正式S00/READY/永続FAILED・利用管理記録・初回作成・一時DB公開・復旧/移行・業務画面は対象外。本番Webの起動/更新入口へ検証機能を接続していない。

### B-13. 作業Cへの申し送り

Lifecycle→DBロックを保持してDatabaseVerifierを呼び、VALIDだけからValidatedDatabaseを受け取る。信頼済みSQL/CSV参照資源は後続でJARから供給する。検証成功と利用管理記録/正式READYを別判定にし、Cだけで503を解除しない。JOURNAL_STATE/UNVERIFIABLEは保全停止し、rw/immutable等で回避しない。各接続/処理終了後にOSロックを逆順解放する。

Web用GameService/JdbcUpdateTransactionは証明付き経路を使い、HTTP値や別パスで証明を流用しない。元ロック解放後は新しい検証が必要。UNKNOWN/recoveryRequiredの同一プロセス内解除を追加しない。業務更新を既存GameServiceの独自TXで外側からラップせず、STEP06～09の同一Connection抽出契約を維持する。

### B-14. 完了判定

**作業Bの実装とWindowsでの検証は完了。** 最終の残存不合格なし。

| 完了条件 | 判定 |
|---|---|
| 正常version 1の検証 | 完了、空/人物/進行中/完了/履歴fixture成功 |
| 不在・形式不正・未対応版拒否 | 完了、DB非生成/非変換 |
| 必要な8テーブル・構造/制約 | 完了、PRAGMA/定義/独立変異で確認 |
| 物理・参照整合性 | 完了、integrity_check/FK検査と補完走査 |
| 固定48枚マスタ | 完了、全6属性・同総点の差を確認 |
| 必要な保存データ論理整合性 | 完了、全試合/回戦・DDL由来検査・個人別検算 |
| Phase1正常データ受入れ | 完了、人工配分/履歴を受入れ、既存8,004維持 |
| 異常DBの非更新拒否 | 完了、本体/関連ファイル比較 |
| 通常接続で空DBを作らない | 完了、ro/rw不在試験 |
| 作業Aの共通ロック接続 | 完了、元ロック確認/終了後拒否 |
| 後続への証明契約 | 完了、固定パス/識別子/元スコープ・証明付き両サービス |
| 全既存回帰 | 完了、JUnit323/Phase1/Node/CLI成功 |
| 実DB・実利用領域保護 | 完了、前後比較一致 |
| 本番503維持 | 完了、Web基盤回帰成功 |

Ubuntu/実CI・配布・実ブラウザ等の未実施を合格へ置き換えず、B-12の範囲と申し送りを維持する。P2-C41/45/46全体、S00/利用管理記録/正式復旧の合格、STEP05-3全体の完了とは判定しない。作業C以降には着手せず、本作業Bの範囲で終了する。

## 作業C：DB初回準備・Lifecycle接続・統合検証（2026-12-08）

### C-1. 目的・範囲・参照

作業Aの共通パス・両OSロック、作業Bの既存DB全検証・固定DB接続を再利用し、新規一時DBの準備・非置換公開と実Webの起動・終了へ接続した。本番の正式作成許可・利用管理記録・READY/永続FAILED・復旧は実装しない。本番WebはDB未準備・業務更新503を維持する。STEP05-4以降へ着手していない。

参照：AGENTS.md、開発方針と採用ルール、phase1-requirements/functional-spec/guide、scoring-design、既存Phase1検証、phase2-requirements/screen-design/design/test-cases、db/DB設計.md、hanafuda_cards.sql、001_add_game_tables.sql、hanafuda_cards.csv、STEP05-1/2結果（D-10/D-11、R-3～5）、本書A/B、README、pom、build/run/development、既存CI、Main/GameService/SqliteDatabase/DatabaseVerifier/ValidatedDatabase、WebApplication/WebConfig/SecurityConfig/StartupController、JdbcUpdateTransaction/UpdateCoordinator等を照合した。

### C-2. 開始状態・基準検証・環境

main、HEAD `3e5045d9e3944ce5777f85cc83f7e4531384b92b`、開始時の作業ツリーはclean。利用者の変更破棄・プロセス停止なし。Windowsで実施（OSVersion表示はMicrosoft Windows NT 10.0.26300.0）、Temurin OpenJDK21.0.12.1、Spring Boot4.0.10、SQLite JDBC3.50.3.0、既存ローカルMaven、Node22.13.0、NTFS。新規依存・バージョン変更・Maven移設・PC全体の環境変更なし。

作業前のoffline clean verify：323件、Failures0、Errors0、Skipped0、BUILD SUCCESS。build.ps1 -Verify：62＋7,778＋164＝8,004成功。前回B最終値との差異なし。証拠領域は `build/phase2-verification/step05-3-C/`（以下「C証拠領域」）、baseline-maven.log、baseline-phase1.log、protected-before.json。本書A/Bの追記前長さ39322 bytes・SHA-256 `7FD4AA5FB9BF240E4D2EEB367D473475EB879C5EEB55BD42647D237977E34906`を保存した。

### C-3. 新規DB準備の契約・順序

1. ApplicationLifecycleがLifecycleProcessLockを取得してから共通DatabasePathsで選択する。リポジトリDBを既定採用しない。
2. user領域・対象DBの作成前存在状態を記憶し、必要な親ディレクトリ準備とDatabaseProcessLock取得後に対象・パスを再確認する。許可なしで未存在親を作る必要がない拒否経路はLifecycleだけ保持して停止する。
3. 信頼できるCreationAuthorityにRequest（処理UUID・正式対象・一時パス・作成前snapshot）を渡す。正式判定・INITIALIZINGの永続保存成功後だけ正常復帰する契約。snapshot欠落を本当の初回と推定しない。正式アダプタはSTEP05-4の担当で、今回の本番には存在しない。作成フラグだけの許可・設定/HTTPの試験スイッチはない。
4. 同一ディレクトリの `.<DB名>.<UUID>.initializing.db` をCREATE_NEWで作る。衝突したファイルを再利用しない。正式対象のロックに加え、今回の内部一時DBにもDB別ロックを取得する。
5. mode=rwで存在する一時ファイルへ接続し、FK有効・timeout5000、BEGIN IMMEDIATE、既存2本のSQL、固定48枚・最終user_version=1、COMMIT、接続closeを実行する。SQL内のBEGIN/COMMITを共有パーサーで外側TXへまとめる。通常接続にrwcを導入していない。
6. 作業BのDatabaseVerifierで一時DB全体を検証する。8表/全制約/版/物理/FK/固定全属性/保存論理の共通検査で、初期化が例外なく終わったことだけを合格にしない。
7. 一時側の証明・接続・ロックを終了し、正式対象の両ロックを保持したまま対象不存在と正規化を再確認して非置換公開する。
8. 正式対象を再検証し、固定ValidatedDatabaseと準備結果を返す。正式配置成功は利用許可成功を意味しない。成功記録とREADYはSTEP05-4へ残す。

一時DB・副ファイル・ロックファイルを失敗時に自動削除しない。公開後の失敗でも正式DBを削除しない。自動再試行・別DB切替え・修復・version0変換なし。ResultはOutcome（PREPARED/REFUSED/FAILED/PUBLICATION_UNCONFIRMED）、Stage、処理ID/対象/一時、公開成功を観測したか、接続終了確認、検証原因を返す。PUBLICATION_UNCONFIRMEDのpublished=falseは対象不存在の証明ではない。

### C-4. 公開APIの調査・利用者合意

Java21 Files.moveのATOMIC_MOVEは既存対象の扱いが実装依存で、OpenJDK21 WindowsFileCopyのatomic分岐はMOVEFILE_REPLACE_EXISTINGを使う。ハードリンクDB非対応を維持し、利用者承認によりWindows既定JDK21 provider・同一ディレクトリ・NTFSだけ、オプションなしmove（MoveFileExのflags=0）を使用する。最終アプリ側確認後に対象が出現する専用fixtureで既存内容の保持と移動拒否を確認した。事前確認だけに依存しない。

実機JDKにもjavap -c -pでWindowsFileCopyを確認し、atomicはiconst_1、通常同一volume分岐はiconst_0でMoveFileExを呼ぶことを照合した（jdk-publisher-bytecode.txt）。OpenJDKには異volumeのcopy分岐もあるため、今回の対応を実体が同一ディレクトリのNTFSへ限定してその分岐へ進む構成を許可しない。

JavaDocの汎用move契約だけで全providerへ保証を広げず、対応条件外・UNCでは拒否する。ATOMIC_MOVE、REPLACE_EXISTING、上書きコピー、ハードリンクへのフォールバックなし。Linuxでの安全な公開は今回未対応。Linuxの既存DB検証/ロック用コードと区別する。電源断時の永続性・配布先全FSの保証まで実証したとはしない。

調査資料：[Java21 Files.move](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/file/Files.html#move(java.nio.file.Path,java.nio.file.Path,java.nio.file.CopyOption...))、[OpenJDK21 WindowsFileCopy](https://github.com/openjdk/jdk21u/blob/master/src/java.base/windows/classes/sun/nio/fs/WindowsFileCopy.java)、[Microsoft MoveFileExW](https://learn.microsoft.com/en-us/windows/win32/api/winbase/nf-winbase-movefileexw)。新規Java/DLL依存・配布時ネットワーク取得は追加しない。STEP05-6で採用JDK/provider契約と配布実行環境を再確認する。

### C-5. 既存DB・固定接続・終了

既存DBは両ロック取得後、Bの読取り検証だけを行う。正常/破損/版0/将来版のいずれにも初回SQLを再実行しない。正常なら固定証明を保持するが、ApplicationLifecycleの状態はPREPARED_AWAITING_PERMISSIONであり正式READYではない。設定由来の1対象を固定し、HTTPにパス選択引数は設けない。

withPreparedDatabaseは将来の正式ReadinessGuard通過後に使用するJava側の資源範囲である。中にUpdateCoordinator受付→SQLite TX→結果確定→draft反映→接続終了までを含める。GameService(ValidatedDatabase)・JdbcUpdateTransaction(control,ValidatedDatabase)が共通証明を使う。既存PathコンストラクタはCLI/既存テスト向け互換経路を維持し、本番Webの業務生成には接続していない。既存GameServiceの業務work抽出/同一TXのnextBaseSnapshotはSTEP06～09。

終了通知で受付を止め、開始済み範囲の終了を待つ。受付カウンター内でDB/ファイルI/Oをせず、後続は既存UpdateCoordinatorのtryLockへ到達して即時拒否できる。ValidatedDatabaseが残存接続を追跡し、停止後は新規接続を拒否、全close確認後にDBロック→Lifecycleを解放する。処理が残る間のタイムアウト解放を設けない。close未確認ならCLOSE_UNCONFIRMEDで保持・停止し、プロセス終了時のOS解放に委ねる。Bの検証close未確認も専用原因を返してこの契約へ接続した。

通常終了・例外終了・強制終了を区別し、残存ロックの存在を所有/正常/初回の証拠としない。再起動は新bootId・空draft/操作記録で、旧要求は拒否する。操作セッション終了とWeb終了を混同せず、recoveryRequiredの解除機能を追加していない。

### C-6. S00と本番の利用範囲

S00はローカルな準備結果を安全な日本語で示す。準備失敗を成功扱いせず、SQL/内部パス/スタックを画面へ渡さない。正式な6状態/永続FAILED/管理記録との照合/ReadinessGuard解禁条件は未実装。純粋GETはメモリ照会だけで初期化を再実行しない。通常業務GETはS00へ戻り、CSRF不正403・正当CSRF付き業務更新も503。既存のセッション・共通エラー・127.0.0.1制限は維持した。実Web HTTP試験を実ブラウザ目視確認とは扱わない。

現段階のDB準備はBean初期化中に同期実行し、待受け開始後にS00を表示する。作成中のHTTP応答を今回の成功範囲へ含めない。正式INITIALIZING/VALIDATING中のS00照会・503応答（P2-C40-02）はSTEP05-4で起動順/非同期実行・終了連携と共に接続・検証する。

### C-7. 変更ファイル・配置

| ファイル | 追加/変更と理由 |
|---|---|
| web/lifecycle/ApplicationLifecycle.java | 新規。プロセス資源、初期状態snapshot、準備、固定DB利用範囲、終了待機 |
| web/lifecycle/DatabasePreparation.java | 新規。信頼できる許可接続点、一時初期化/全検証/公開/結果。package-private I/O境界を使用し、障害を起こす実装はtestのみ |
| web/lifecycle/DatabasePublisher.java | 新規。承認済みWindows範囲の非置換公開、未対応拒否 |
| web/lifecycle/DatabaseResources.java | 新規。既存SQL/CSVのclasspath読込み、共通Verifier生成 |
| persistence/ValidatedDatabase.java | 接続追跡・終了受付停止・close確認。元ロック/固定実体検査は維持 |
| persistence/DatabaseVerifier.java | 検証時の接続終了未確認を区別して保全停止 |
| persistence/SqliteDatabase.java | 既存SQL実行パーサーを初期化から共用可能にした。CLI initのCREATE_NEW/TX維持 |
| io/CsvCardMasterReader.java | InputStream経路を同じCSVパーサーへ追加。別マスタ定義なし |
| web/config/WebConfig.java | 起動/終了Bean接続。正式許可アダプタは未登録 |
| web/controller/StartupController.java・templates/startup.html | 安全な準備結果表示。GET再実行なし、業務未解禁 |
| pom.xml | 既存2SQL/CSVだけをdb-bootstrapへ無加工同梱。依存の追加/版変更なし |
| .gitignore | DB隣のruntime lock・未公開initializing.dbを生成物として除外。既存ファイルの削除なし |
| db/verify-schema.mjs | 設計14.6に従い旧migrationという検証名/変数を新規初期化へ整理。SQL・12期待値を維持 |
| DatabasePreparationTest.java・WebLifecycleProcessTest.java・LifecycleUpdateTest.java | 新規。初期化/障害/実Web別JVM/更新共通制御との結合 |
| phase2-design.md・phase2-test-cases.md・README.txt・本書 | 合意した公開範囲・接続契約・検証境界・記録/利用案内 |

削除ファイルなし。DDL・固定CSV・Phase1計算・Main・Aのパス/両ロック・UpdateCoordinator/OperationStore/SecurityConfig・既存テスト期待値は変更していない。生成物はC証拠領域と従来のbuild/tmp・build/classes・build/step5等、Mavenはtarget。子JVM全てに専用home/tmp/sqlite.tmpdirを明示し、未知ファイルの削除・プロジェクト外の新規アプリ固有ファイル・環境全体の変更なし。

### C-8. ケースと自動テストの追跡

| 設計ケースID | 今回の基盤・主なクラス/メソッド | 今回の結果と後続境界 |
|---|---|---|
| P2-C40-01 | DatabasePreparationTest.authorizedCreationVerifiesAndPublishesOnlyOneDatabase / bundledResourcesAreIdenticalToAuthoritativeFiles / lifecyclePassesPreDirectorySnapshotToTrustedAuthorityAfterBothLocks | 初期化/全検証/非置換配置成功。正式初回判定・開始/成功記録・READYは05-4、配布オフラインは05-6 |
| P2-C40-02 | independentFailuresPreserveFilesAndDoNotAutomaticallyRetry（12独立障害）、WebLifecycleProcessTest.actualWebS00AndValidCsrfStillRejectUpdatesAndDoNotExposeInternals | 不完全物の未公開、停止・503成功。正式INITIALIZING中の各HTTPは05-4 |
| P2-C40-03 | WebLifecycleProcessTest.concurrentFirstPreparationIsRefusedBeforeTemporaryCreation | 許可接続点の同期中に別JVMが拒否、作成は先行だけ。正式管理記録付き競合は05-4 |
| P2-C41-01/02 | lifecyclePreservesSavedDataAndDrainsBeforeUnlockAndInvalidatesEvidence、terminationReleasesLocksWithoutDeletingLockFilesAndRestartChangesBootId、BのDatabaseVerifierTest | 保存済み人物/試合/回戦/札/役/点保持・再検証成功。既存利用登録/READYは05-4、実画面は06～09 |
| P2-C43-01/02 | productionDoesNotCreateMissingDatabaseOrUserAreaAndNeverGrantsReady、productionFlagsDoNotAuthorizeCreationButTrustedTestConfigurationExercisesRealLifecycle | 不在の無条件作成/別DB切替えなし。利用済み履歴の正式判定は05-4 |
| P2-C44-01/02 | noAuthorityAndDeniedStartRecordNeverCreateTemporaryDatabase、anyExistingTargetIsNeverInitialized（正常/不正/0/2）、invalidPathAndPartialLockFailureHaveNoDatabaseEffects | 許可なし/既存/不正パス/ロック拒否を保全停止。設定と履歴の正式組合せは05-4 |
| P2-C44-03 | lateTargetAndTemporaryNameCollisionPreserveUnknownFiles、publisherDoesNotReplaceTargetCreatedInsideFinalMoveWindow、independentFailures...beforePublish | 未知一時ファイル・遅着正式対象の非上書き成功。native API内部の競合時点はAPI/実装契約も照合 |
| P2-C45-01・P2-C46-01 | anyExistingTargetIsNeverInitialized、B DatabaseVerifierTest全51件を維持 | 非対応/構造/物理/マスタ/保存不正を変更せず拒否。正式S00分類/記録は05-4 |
| P2-C45-02/03・P2-C46-02 | Bの読取り全検証の拒否基盤を維持 | 復元/正式登録コマンドは未実装、受け入れ未合格。05-5で結合 |
| P2-C47-01 | 作成許可未確認停止と初期snapshot契約 | 管理記録自体の欠落/破損/不明状態判定は05-4、全体未合格 |
| P2-C47-02 | independentFailures...afterPublish | 公開後の再検証失敗でもDB保全。成功記録失敗と記録修復は05-4/05-5 |
| P2-C47-03/04 | UUID・CREATE_NEW・失敗物保持の基盤 | 再試行/由来/ユーザーデータ不在/保全資料照合は05-5、未実施 |
| P2-C47-05～08 | 共通ロック・固定DB全検証の基盤 | 復旧ID/履歴/原子的記録/冪等性の正式コマンドは05-5、未実施 |
| P2-C47-09 | 保存DBの非再初期化・再検証 | 復旧通常起動/業務画面の全履歴照合は05-5・06～09・10、未実施 |
| P2-C55-01 | actualWebBlocksEveryCliUpdateButAllowsReadonlyAndOtherDatabase | 実Web対9更新入口でDB接続前拒否、bytes/mtime/副ファイル不変、終了後新規要求成功 |
| P2-C55-02 | cliFirstAndPathAliasRefuseActualWebWithoutDatabaseChanges、invalidPathAndPartialLockFailureHaveNoDatabaseEffects | CLI先行→実Web拒否・部分資源終了成功。復旧コマンドは05-5 |
| P2-C55-03 | actualWebBlocksEveryCliUpdateButAllowsReadonlyAndOtherDatabase、concurrentFirstPreparationIsRefusedBeforeTemporaryCreation | 同home/異DBも実Web拒否。専用コマンド同士/両先行順は05-5 |
| P2-C55-04 | LifecycleUpdateTest全5件、A ProcessLocksTest | Lifecycle→DB→Coordinator→SQLite。コミット再送/rollback/UNKNOWN/反映失敗停止成功。業務別workは06～09 |
| P2-C56-01/02 | actualShutdownDrainsActiveConnectionBeforeAllowingOtherProcesses / failedConnectionCloseRetainsProcessLocksUntilProcessTermination / termination...（正常/例外/強制） | 終了順・close未確認保持・残存ファイル再取得成功。配布起動元は05-6 |
| P2-C57-01 | cliFirstAndPathAliasRefuseActualWebWithoutDatabaseChanges、Aパス/実hardlink検証 | 表記差の迂回拒否を維持。実行OSはWindows、Linux実行未確認 |
| P2-C57-02/03 | actualWebBlocksEveryCliUpdateButAllowsReadonlyAndOtherDatabase、A readonlyMissing... | 別DB更新/真の読取り許可、不在読取りでDB/lock生成なし |
| P2-C58-01～03 | noAuthorityAndDeniedStartRecordNeverCreateTemporaryDatabase / invalidPathAndPartialLockFailureHaveNoDatabaseEffects / startupExceptionAndNonloopbackConfigurationReleaseAcquiredResources、Aロック失敗検証 | 失敗時DB非更新・部分取得解放成功。正式管理記録/永続FAILEDの非変更は05-4/05-5で再確認 |

実装対応はAのDatabasePaths/LifecycleProcessLock/DatabaseProcessLock/Main、BのDatabaseVerifier/DatabaseSchema/ExistingDatabaseConnections/ValidatedDatabase/GameService、CのApplicationLifecycle/DatabasePreparation/DatabasePublisher/DatabaseResourcesと各Web接続。関連ケース本文への追加境界はID/既存期待値を維持して追記した。207設計ケース・76受け入れ条件の全体合格ではない。

### C-9. 障害・別JVMの観測結果

一時create、DDL途中、マスタ10枚目、user_version、commit前、commit適用後応答不明、rollback失敗、close応答不明、初期化後version不正、最終確認後の対象出現、公開I/O例外、公開後version不正を独立fixtureで注入した。正式/一時の存在・内容、公開済み/接続終了フラグ、接続/公開回数、rollback通過、delegate close、保持ロックを確認した。commit結果を推定して公開せず、一時DB/旧対象を保全する。

実WebはSpringApplicationで起動し、起動完了後のstdout通知で親と同期。初回準備は開始接続点で停止し、終了中接続はCountDownLatch＋stdinで解放した。sleepの時間差だけに依存しない。正常・例外・強制終了、起動途中例外、loopback設定拒否、close失敗後のOSロック保持を検証した。強制終了はテスト自身の子Processだけに限定した。再起動時のbootId変更・空draftに加え、LifecycleUpdateTestで旧フォーム/トークン/操作照会の非復元を確認した。

障害を起こすクラス、作成許可のテストBean、CSRF取得用試験Controller、Worker mainはsrc/testだけ。本番構成で試験URL404、配布JARに試験クラスを含まないことを確認した。I/O依存境界の存在を、本番障害スイッチ公開と混同しない。

### C-10. 回帰の最終結果

| 検証 | 結果・証拠 |
|---|---|
| 最終offline Maven clean verify | **Tests run 365、Failures0、Errors0、Skipped0、BUILD SUCCESS**。final2-maven.log、final-tests.json、target/surefire-reports |
| Phase1 build.ps1 -Verify | **62＋7,778＋164＝8,004成功、exit0**。final-phase1.log。JUnitブリッジ3件の内部項目をJUnit件数へ二重加算しない |
| Nodeデータ | 48枚/12月/種別/264点・CSV/SQL/SQLite一致、正常4、不正12、役41成功。final-node-data.log、node-exits.txt |
| Node DB構造 | 12成功、exit0。名称整理後final2-node-schema.log。実DBは読取り、変異はメモリDBのみ |
| Phase1 CLI | run.ps1 -Developmentで専用wrapper.db init/players両exit0・空配列。final-cli-*.log/exits.txt。Java直接入口の9更新拒否は実Web子JVMでも成功 |
| STEP05-1 | WebFoundationTest10/WebConfigTest1成功。実HTTPのCSRF/セッション/S00/503/共通エラー、loopback制限を維持 |
| STEP05-2 A～D | 従来258件を維持。所有・期限・NEW/EDIT・token/revision/世代・OperationStore・UNKNOWN/recoveryRequired・結果/反映・照会成功 |
| STEP05-3 A/B/C | A10とB55増分を維持。C追加42（準備26＋実Web11＋更新結合5）。本番未準備保護も成功 |

| テストクラス | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| jp.hanaawase.web.application.DatabaseUpdateMvcTest | 4 | 0 | 0 | 0 |
| jp.hanaawase.web.application.DatabaseUpdateTest | 55 | 0 | 0 | 0 |
| jp.hanaawase.web.application.LifecycleUpdateTest | 5 | 0 | 0 | 0 |
| jp.hanaawase.web.application.RoundDraftServiceTest | 48 | 0 | 0 | 0 |
| jp.hanaawase.web.application.UpdateCoordinatorTest | 31 | 0 | 0 | 0 |
| jp.hanaawase.web.application.ValidatedDatabaseUpdateTest | 1 | 0 | 0 | 0 |
| jp.hanaawase.web.config.WebConfigTest | 1 | 0 | 0 | 0 |
| jp.hanaawase.web.InputTokenHttpTest | 1 | 0 | 0 | 0 |
| jp.hanaawase.web.lifecycle.DatabasePreparationTest | 26 | 0 | 0 | 0 |
| jp.hanaawase.web.lifecycle.DatabaseVerifierTest | 51 | 0 | 0 | 0 |
| jp.hanaawase.web.lifecycle.ExistingDatabaseConnectionsTest | 2 | 0 | 0 | 0 |
| jp.hanaawase.web.lifecycle.ProcessLocksTest | 10 | 0 | 0 | 0 |
| jp.hanaawase.web.lifecycle.WebLifecycleProcessTest | 11 | 0 | 0 | 0 |
| jp.hanaawase.web.OperationSessionHttpTest | 1 | 0 | 0 | 0 |
| jp.hanaawase.web.Phase1CandidateExchangeTest | 102 | 0 | 0 | 0 |
| jp.hanaawase.web.Phase1ConnectionTest | 3 | 0 | 0 | 0 |
| jp.hanaawase.web.Phase1RegressionTest | 3 | 0 | 0 | 0 |
| jp.hanaawase.web.WebFoundationTest | 10 | 0 | 0 | 0 |

途中記録：compile1成功、preparation1は25件成功、process1は10件成功。update1の新規テストでConnectionsのIOExceptionをラップし忘れたコンパイル失敗、update2で既存のUNKNOWN/反映失敗が「例外＋手動照会」の契約である点を誤ったErrors2を記録した。新規テストを既存契約どおりに修正し、update3は5件成功。旧テストや本番期待値の緩和はない。final-mavenは追加snapshot/初回同期/保存済みfixture補強前の363件成功として残し、最終は全ソースを再コンパイルしたfinal2-mavenを採用する。Nodeのexperimental警告・既存CLIのSLF4J警告は終了コードの失敗と区別する。

結果追記用の生成PowerShellヘルパーで、UTF-8 BOMなしの日本語をWindows PowerShellが誤解釈して構文エラーとなった。本文追記前に停止しており、生成ヘルパーをUTF-8 BOM付きへ変更して再実行した（finish1-error.txt）。アプリコードやテスト結果の不合格ではない。

### C-11. 実データ・関連領域の保護

protected-before/after.jsonは完全一致、protection-comparison.txtはMATCH。

実DB SHA-256は前後とも `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、更新UTC `2026-11-26T07:29:41.1323964Z`。journal/WAL/SHM/実DB.lockは前後不存在。2SQL・固定CSVのSHA/サイズ/更新日時も不変。実利用 `C:\Users\academia\.hanaawase` と `.hanaawase-lifecycle.lock` は前後不存在で、新規作成なし。不存在をhash未取得と混同していない。保護対象はprotected-before/after.json、比較はprotection-comparison.txt。本書A/Bの先頭39322 bytesもSHA一致（results-AB-comparison.txt）。実DBの更新・hardlink作成・初期化・復元試験なし。

### C-12. 横断ソースレビュー・Git/CI・問題点

パス選択/リンク同一性はAの共通関数、検証はBの共通Verifier、DDL/CSVは既存固定資源を共用。CLI9更新はJava入口でDBロック、7読取りはmode=ro、WebはLifecycle→DBを起動から終了まで保持する。初期化は正式対象の両ロック下、通常更新はさらにCoordinator→SQLite。HTTPからの任意パス/新規作成入口はなく、現行本番業務POSTは全て503。起動に不要なCoordinatorを取得しない。既存DB上書き・失敗物削除・自動修復/移行/フォールバック・recoveryRequired解除・仮READYは見つからない。

未実装の業務入口は06～09で固定証明＋正式利用許可＋withPreparedDatabase＋既存Coordinatorへ接続する。GameServiceの自己TXを外側でラップして観測済みと見なすことは引き続き禁止。既存Pathコンストラクタを新Web更新へ無条件採用しない。起動管理の準備結果だけでは業務サービス生成・更新許可を成立させない。

git diff --check成功、既存のLF→CRLF予告のみ。生成物/ローカルMaven/cacheの除外を維持し、DB隣のlockと未公開initializing.dbも除外した。新規7ソース/テストは除外されず未追跡の作業ツリーへ残した。commit/push/reset/clean等は行っていない（Maven cleanのみ利用者指定で実施）。GitHub Actionsは既存Ubuntu Java21/Maven verify/Phase1の設定を読み、変更していない。CI実行結果・Ubuntu実行は未確認。ネットワークCI基盤を先行変更していない。

| 優先度 | 残件・対応 |
|---|---|
| P0/P1 | 実施したWindows基盤範囲に残存不合格なし |
| P2 | Ubuntu/Linux実行・配布先JDK/OSコマンド・任意FSは未確認。Linux新規公開は承認済み未対応で拒否。正式な対応拡張は別途設計・承認して行い、今回の範囲を越えて対応済みにしない |
| P2 | native close/OS資源解放失敗、ACL拒否、電源断の実障害は未実測。専用proxy/I/O障害と実子JVM強制終了の範囲を区別。配布/実機で05-6・10が再確認 |
| P3 | 既存CSRF文書位置、GameService業務TX抽出・baseSnapshot、画面導線等の旧D-10/R-4残件は各担当工程を維持。今回のDB起動で解決済みにしない |

実ブラウザ目視/モバイル実機/実戦、正式管理記録・復旧コマンド・READY・配布オフライン/新規cloneは未実施。native API内の正確な競合位置への介入や全故障/全ファイルシステムの網羅はしていない。

### C-13. 後続工程への引継ぎ・解決条件

| 担当 | 今回の接続点と残る責務 | 解決条件 |
|---|---|---|
| STEP05-4 | Lifecycle後の領域作成前snapshot＋共通パス選択へ管理記録を供給。両ロック後に履歴・対象・設定を最終照合 | 初回/利用済み/消失/不正/不明を区別し、ロック用作成領域を初回喪失と誤認しない |
| STEP05-4 | CreationAuthorityとRequest（opId/target/temp/snapshot） | 正式許可＋INITIALIZING保存成功後だけ戻る。snapshot未供給や記録不明を許可しない。開始記録失敗ならDB作成0 |
| STEP05-4 | Preparation.Result（工程/公開観測/close確認/原因/固定証明） | 成功記録後だけ正式利用許可。公開後記録失敗はDBを保持し停止。失敗記録/記録自体の保存失敗も安全停止 |
| STEP05-4 | S00/ReadinessGuard、異常終了・FAILED永続化 | 準備成功とREADYを区別し、通常業務の読取り/表示準備/更新へ正式ガードを接続。ロック取得失敗時に永続FAILEDを勝手に書かない |
| STEP05-5 | 保全した一時/正式/副ファイル/処理ID、共通両ロック・B全検証 | バックアップ/別未使用先への復元/正式再試行/記録修復/専用コマンドを実装検証し、履歴・元DBを保持。異常一時DBを通常起動で削除/再利用しない |
| STEP05-5 | 公開成否不明/公開後失敗/未確認close | プロセス・接続終了後に実ファイルと記録を照合して明示的に復旧。ロック再取得だけで正常認定しない。version0移行は追加しない |
| STEP05-6 | 同梱3資源・Windows限定publisher・fsutil・既存CI・起動終了 | 正式Wrapper/JAR/依存資源/オフライン/CI/配布JDK/OSコマンド/終了手順を確認。Linux公開を既に対応済みとしない |
| STEP06～09 | 固定ValidatedDatabase、GameService/Transaction生成契約、withPreparedDatabase | 正式許可後、全業務更新をCoordinatorへ接続。同一Connectionで業務比較/SQL/nextBaseSnapshot、commit後の結果/draft反映と受付終了まで保護 |
| STEP10 | 207ケース・実機/実戦・復旧後履歴 | 76条件の全体受け入れを完成。今回の基盤試験と別に判定 |

旧STEP05-1の未準備保護、STEP05-2 D-11の両ロック・CLI・取得/解放契約とR-4の05-3担当は今回のWindows基盤で接続した。旧D-10の業務TX/Mapper/入力/結果ID/照会先・実機/CIは後続へ残る。A/Bの申し送りのうち初回準備・実Lifecycle・固定接続・close順は今回解決、正式許可/記録/READY/復旧/配布は上表に担当・解決条件を維持した。

### C-14. 利用者が確認する安全な手順

プロジェクトルートのPowerShellで実行する。以下はbuild配下の専用home/tmp/DBだけを使う。起動中の自分の検証サーバーは起動元でCtrl+Cにより終了し、終了ログとプロセス終了を確認してからMaven cleanを行う。他の利用者プロセスを停止しない。

```powershell
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
```

専用起動例（実行のたびに新しい領域）。DB不存在による無条件作成がないことを確認できる。保存データを持つ専用fixtureと実Webの全競合は上記Mavenテストが自動で行う。

```powershell
$verificationRoot = Join-Path (Get-Location).Path ('build/phase2-verification/manual-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path "$verificationRoot/home","$verificationRoot/tmp","$verificationRoot/tomcat" | Out-Null
& java "-Duser.home=$verificationRoot/home" "-Djava.io.tmpdir=$verificationRoot/tmp" "-Dorg.sqlite.tmpdir=$verificationRoot/tmp" `
  -jar .\target\hanaawase-1.0.0.jar "--hanaawase.database-path=$verificationRoot/not-created.db" `
  "--server.tomcat.basedir=$verificationRoot/tomcat" --server.address=127.0.0.1 --server.port=18080
# 起動元でCtrl+C。ブラウザを閉じるだけでは停止しない。
```

ブラウザまたは別PowerShellの `Invoke-WebRequest http://127.0.0.1:18080/startup` でS00を確認する。正常な利用許可は未実装の案内が期待結果。DBは作らず、専用homeのLifecycleロックと専用DB隣のlockは生成/残存し得る。残存lockを削除して競合を回避しない。標準ポート8080や上記18080が利用中なら、先行プロセスを無断停止せず自分の検証用ポートを変更する。

`-Duser.home`なしの通常java -jarや従来run-web-dev.ps1は実利用homeの固定ロック等を作成する可能性がある。上記の隔離起動を検証用に使い、実DB/実homeで初期化や異常注入を行わない。専用fixtureの作成・更新を試す場合も、Mavenのtest専用Authority/Workerに任せ、本番の作成許可スイッチを探したり追加したりしない。

### C-15. 作業Cの判定

承認されたWindows JDK21/NTFSの基盤範囲で完了。初回準備・非置換公開・既存DB保持・実Web Lifecycle・終了/異常停止・共通更新制御との統合・回帰・保護対象非変更を確認した。Linux公開、正式利用管理記録・READY・復旧・配布/実機受け入れは完了範囲に含めない。

## STEP05-3総合判定

| 完了条件のまとまり | 判定 |
|---|---|
| A：パス/リンク同一性・Lifecycle/DBロック・全CLI更新・別JVM排他 | Windowsで完了、既存テスト維持 |
| B：version1/8表/全制約/物理/FK/固定48枚/保存論理・非更新拒否・安全な固定接続 | 完了、A/B全回帰維持 |
| C：作成許可接続契約・一時初期化/全検証・非置換公開・既存DB非再初期化 | 承認済みWindows範囲で完了。正式許可は05-4 |
| C：実Web起動/終了・処理/接続終了後の解放・正常/例外/強制・共通更新基盤 | 基盤完了。正式異常終了判定は05-4 |
| 回帰・実DB/実利用領域保護・本番503 | 完了、上記証拠参照 |
| 05-4/05-5以降の責務と接続点 | 明示済み、先行実装なし |
| Ubuntu実行・Linux新規公開・配布/実機/207ケース全体 | 未確認または未対応。全体合格とはしない |

**STEP05-3は承認済みWindows対応範囲の基盤として完了。STEP05-4へ着手可能。** 次工程ではC-13の正式管理記録・許可・FAILED/S00/ReadinessGuardを完成させること。本番業務更新は今回解禁していない。STEP05-4には着手せず、本記録と検証結果の報告でSTEP05-3を終了する。

## STEP05-3-R：重大不具合の補修・回帰検証（2026-12-08）

### R-1. 範囲・基準・配置

レビューのP1 S53-R01/R02をSTEP05-4開始前に補修する。AGENTS.md、開発方針と採用ルール、Phase2要件/画面/設計/ケース、STEP05-1/2/3結果、DB設計、現行ソース/テスト、レビューのfindings.json/ReviewProbe.java/専用DBを照合した。開始HEADは`8da93f70519e33a43722969b5072634e7db0d5e4`、作業ツリーclean。先行成果物・レビュー証拠は削除/改変しない。

Windows、Temurin JDK21.0.12.1、プロジェクト所在CドライブNTFS。依存・pom・CI・PC全体の環境設定は変更せず、Mavenは既存build/ci-m2からoffline実行。追加fixture/home/tmp/ログ/旧ソース参照ビルドは`build/phase2-verification/step05-3-R/`（以下R証拠領域）。既存テスト固有のbuild配下home/DBとtargetも使用する。実利用DB・home・バックアップへの更新なし。STEP05-4、管理記録、READY、自動DB作成・本番業務更新、version0移行は追加しない。

### R-2. 修正前の再現

ソース補修前に追加JUnitを実行した`before-reproduction.log`では20実行、Failures8、Errors0、Skipped0。内訳はR01のruntime-close/runtime-close-runtime/isClosed/force-runtime-closeの4失敗、R02の引用数値CHECK・引用DEFAULT・レビュー異常DBの3失敗、および追加テストの変異対象文字列が存在しなかったfixture不備1失敗。このfixtureは実在する引用関数変異へ訂正した。既存テストは変更して合格させていない。主要不具合の再現条件・期待値は修正後も同じ。

さらにHEADの元Javaソースをgit archiveでR証拠領域へ展開・隔離コンパイルし、レビューと同一の未変更ReviewProbeを実行した。`baseline-source.zip`、`baseline-classes/`、`baseline-compile.log`、`original-probe-before.log`が証拠。作業ツリーの巻戻し/置換は行っていない。修正後は同一Probeを修正後クラスに対して実行した（`original-probe-after.log`）。

| 条件 | 元HEADの結果 | 修正後の同一Probe |
|---|---|---|
| month=1.5によるIllegalArgumentException＋接続close前SQLException | MASTER_MISMATCH、close後CLOSED、実接続open、両ロック取得可 | CONNECTION_CLEANUP_UNCONFIRMED、CLOSE_UNCONFIRMED、実接続open、両ロック取得不可 |
| 主SQLException＋接続close前SQLException | CLOSE_UNCONFIRMED、両ロック保持 | 同じ安全停止を維持 |
| CHECKのBETWEEN 1 AND 255→BETWEEN "1" AND 255 | VALID/NONE | UNVERIFIABLE/SCHEMA_MISMATCH |
| 同じ入力の実SQL比較 | 正常式1/異常式0、異常DB複製のplayer-addはCHECK違反、正常対照は成功 | 同じSQL動作を確認。検証の受入れ判定を修正 |
| DB非変更 | SQL/非SQL/引用CHECKの検証前後hash不変 | すべて不変 |

### R-3. S53-R01の原因・補修・終了契約

根本原因はVerifierのcatch分岐ごとに終了未確認の判定が分散し、主例外が非SQLのとき接続集合とclose失敗を確認しなかったこと。さらに終了失敗時の接続参照や主例外の保持が取得途中/準備処理で不足していた。

Verifierは単一の例外処理入口で接続管理状態と型付き終了未確認情報を先に確認する。原因・抑制例外を循環防止付きで走査し、主例外の型を終了判定に使わない。rollback失敗は主例外の抑制情報として保存する。Result.failureとLifecycle.failureに内部診断を保持し、close未確認時は証明/接続/例外を強参照で保持する。失敗結果に利用可能なdatabaseは返さない。

ExistingDatabaseConnections.closeConfirmedはclose正常復帰とisClosed正常trueを必要とする。close例外、isClosed例外、falseは型付き未確認例外とし、対象Connection参照を保持する。既存テストが要求する「物理close後でもclose例外なら未確認」を維持した。Statement等のclose例外があるだけでは接続未確認とせず、接続自身の終了確認が成功すれば通常解放する。

固定ValidatedDatabaseは接続構成途中の失敗も登録し、後続の同一性検査前から所有を記録する。未確認closeでは登録を外さずclosingとし、新規接続/通常操作を拒否する。Preparationも初期化失敗とclose失敗を別々に保存し、一時DB接続参照・一時ロックを保持、connectionsClosed=falseをLifecycleへ返す。Lifecycleは未確認時CLOSEDにせずCLOSE_UNCONFIRMEDとなり、両OSロックを保持して通常利用を再開しない。安全に終了できたときだけ既存のDB→Lifecycle順で解放する。

利用中の固定接続のclose/構成が失敗した場合も、isClosingのメモリ状態をLifecycleの受付で確認し、次のコールバック自体を拒否する。DBパス検査等のI/Oを受付内へ追加しない。取得途中の主例外と終了失敗を証明側にも保存し、終了時に再びcloseが失敗した場合にも元原因を診断へ残す。

横断調査で通常CLI更新にもtry-with-resourcesが接続未確認のままDBロックを解放する同種経路を確認した。既存接続にも終了確認proxyを適用し、Main.executeは主例外/原因/抑制情報に終了未確認がある場合にDBロックを保持する。同一JVMの再更新は共通ロックで拒否される。通常CLIのmainは失敗時に終了する。CLIにはLifecycleロックを追加しない。JdbcUpdateTransactionの接続取得前失敗も同じ原因/抑制情報の判定へ統一し、UNKNOWNの安全停止を維持する。

追加の例外情報調査では、SqliteDatabase.transactionのrollbackが非SQL例外を返すと元の主例外を隠すことも確認した。rollbackのSQL/非SQL/Errorを抑制情報へ付け、PreparationでもErrorを含めて主例外を保存するよう整合した。Verifier/CLI/Preparationの非SQL主例外＋非SQL rollback失敗＋接続close失敗の三重条件を追加し、主例外・rollback・closeのすべてが診断に残ることを確認する。

### R-4. S53-R02の原因・補修・比較範囲

根本原因はcanonicalTokensが位置を問わず引用を除去し、数値1と二重引用符の"1"を同一文字列へ変換したこと。CHECK以外にもDEFAULT値の正規化で同じ欠陥があり、DEFAULT 12→DEFAULT "12"を見逃した。

引用を外せる範囲をTABLE/INDEX/REFERENCES直後の単純ASCIIオブジェクト識別子に限定した。式中の引用、数値/文字列/引用トークンの種別、単引用内部の大小文字/空白、演算子/括弧を保持する。数値の小数・指数・16進表現は一つのトークンとして読む。無引用部分の大文字小文字はASCIIだけを正規化する。式中の引用関数等、限定照合で証明できない差は拒否する。SQL全体の意味判定器・制約別の個別例外は追加しない。

table_xinfoのDEFAULT、全sqlite_schema定義、CHECK、FK、索引/照合順序の利用箇所を確認した。FK/索引は既存メタデータの比較と定義比較を維持する。正常のversion1/8表、保存済み試合、TABLEの3種類の引用とREFERENCESの引用、コメント/改行/キーワード大小文字差を受入れる。CHECKの引用数値/文字列/範囲/式、文字列の大小/空白、DEFAULTのリテラル種別、FK動作の変異は拒否する。

レビューの`probe-run2/quoted-constraint.db`と`normal-control.db`の両方を新しいテスト領域へコピーし、検証と実player-addを比較した。検証対象自身への試験書込みは行わず、実更新はさらに別のコピーだけに実施する。レビュー成果物がないcloneでも同じ変異を生成して回帰できる。検証前後で本体/副ファイルのhash・サイズ・mtimeを照合する。

### R-5. 変更ファイル・テスト対応

| ファイル | 変更 |
|---|---|
| src/main/java/jp/hanaawase/persistence/DatabaseVerifier.java | 全例外共通の終了判定、原因保持、rollback抑制 |
| 同ExistingDatabaseConnections.java | 終了確認、接続参照付き例外、原因/抑制走査、既存接続proxy |
| 同ValidatedDatabase.java | 取得途中/close失敗時の接続所有、受付停止、終了確認 |
| 同DatabaseSchema.java | 引用/文脈/数値トークンを保持する限定正規化 |
| 同SqliteDatabase.java | 非SQL rollback失敗でも主例外を保持 |
| src/main/java/jp/hanaawase/web/lifecycle/DatabasePreparation.java | 主例外・close例外・未確認接続/一時ロック保持、診断結果 |
| 同ApplicationLifecycle.java | 診断保持、未確認終了の原因伝達、両ロック保持 |
| src/main/java/jp/hanaawase/Main.java | CLI接続未確認時のDBロック保持 |
| src/main/java/jp/hanaawase/web/application/JdbcUpdateTransaction.java | 取得失敗の終了未確認を原因/抑制から判定 |
| src/test/java/jp/hanaawase/web/lifecycle/ConnectionCleanupRegressionTest.java（新規） | 隔離子JVMで複合例外、close/status失敗、固定接続/初期化/CLI、別JVM排他、終了後取得/データ保持 |
| 同DatabaseVerifierTest.java | リテラル/DEFAULT/FK等の変異、引用識別子正常対照、実レビューDBとplayer-add比較を追記 |
| phase2-design.md / phase2-test-cases.md / 本書 | 安全契約・追加回帰と実施結果 |

削除なし。既存テストの削除・無効化・期待値緩和なし。8テーブル・DDL・札マスタ・得点計算・固定fixture・依存関係は変更していない。新規テストはPhase1単独javacから除外される既存webテスト配下に置いた。追加ケースIDと既存P2-C41/45/46/55～58との対応はphase2-test-cases.mdのR追加表、既存全クラスの実行数はR証拠領域の最終集計を参照する。

### R-6. 検証結果・コマンド・証拠

最初の補修後個別回帰は97件（接続10、準備26、検証61）、Failures/Errors/Skippedすべて0（after-individual.log）。その後、横断補修を含む追加回帰33件（接続18、スキーマ15）もすべて成功（after-reproduction.log）。最終版では実マスタのfractional month複合例外、close正常復帰でも未終了、Statement終了例外の安全解放を追加した。

最初の全統合回帰は401件すべて成功（final-maven.log、integrated-first-reports/）。その後、上記rollbackの非SQL例外による主例外隠蔽への補修と3ケースを追加したため、最終ソースで全統合回帰を再実行する。最初の成功を最終ソースの成功へ読み替えない。

rollback追加版の個別R01は24件、R02は15件、すべて成功（final-r01.log、final-r02.log）。その後の全回帰final2-mavenは、利用中の固定接続未確認時の即時受付拒否を追加するため、自分が起動したSurefire JVM PID11272（同ログのPIDと起動日時を照合）を意図的に終了して中断した。final2のBUILD FAILUREはこの中断によるもので、成功証拠に含めない。既存失敗ログは保持する。

即時受付拒否を含む個別R01は25件すべて成功（final-r01-admission.log）。追加したConnection保持フィールドは、Phase1相当の`javac -Xlint:all -Werror`による事前検査でserial警告となった（connection-lint.log）。非直列化のtransient参照として修正し、稼働中の自分のSurefire JVM PID13568を停止した（final3-interruption.txt）。final3-mavenもこの意図的中断による失敗ログとして保持する。最終ソースはPhase1単独の厳格コンパイルと全8,004項目が成功、exit0（final-phase1.log、final-phase1-exit.txt）。最終全回帰はfinal4-maven.logで判定し、final2/3を成功証拠に含めない。

最終統合検証の件数・ログ・保護対象比較はR-8の確定結果を参照する。Maven/Phase1を同時に走らせず、全テストを削除/skipせず実行した。

```powershell
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' '-Dtest=ConnectionCleanupRegressionTest,DatabaseVerifierTest#s53r02*' test
& .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress -o '-Dmaven.repo.local=build/ci-m2' clean verify
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
& ./build/phase2-verification/step05-1/tools/node.exe build/phase2-verification/step05-3-R/prepare-node.mjs
& ./build/phase2-verification/step05-1/tools/node.exe build/phase2-verification/step05-3-R/node-fixture/samples/verify-data.mjs
& ./build/phase2-verification/step05-1/tools/node.exe build/phase2-verification/step05-3-R/node-fixture/db/verify-schema.mjs
git diff --check
```

元Probe再検証はR証拠領域のbaseline-source.zipを隔離コンパイルし、同じReviewProbeクラスを旧/新のクラスパスに対して実行。user.home/java.io.tmpdir/org.sqlite.tmpdirはすべてR証拠領域へ指定した。baseline-compile.logとoriginal-probe-before/after.logを保存。実利用homeでのアプリ起動、実DBへの初期化/業務更新は行っていない。

NodeはPATH上には存在せず、過去工程の検証専用node.exeを明示指定した。prepare-node.mjsは既存スクリプトと固定入力を隔離ミラーへそのままコピーし、既存DDLから専用DBを構築する。Nodeの既存テスト自身と期待値は変更せず、実DBを参照しない配置で実行した。データ検証は48枚/264点・正常4・不正12・役41、スキーマ検証は12項目成功、両exit0。SQLite experimental警告は既存どおり。

### R-7. 横断調査・残件・改訂判定

| 重要度 | 問題・再現条件・影響 | 対応と05-4開始前の要否 |
|---|---|---|
| P1 / R01同種 | 通常CLI更新の初期読取り/更新接続close失敗でDBロックを解放する経路 | 開始前対応が必要として今回補修、専用JVM cli-*で再取得拒否/終了後取得を検証 |
| P1 / R01同種 | 固定接続の構成/同一性検査途中の失敗、Preparationの主例外とclose失敗の重複で所有/原因情報不足 | 開始前対応として今回補修。setup/fixed/prep系で停止と保全を検証 |
| P1 / R02同種 | DEFAULT 12→DEFAULT "12"を同じ正規化で受入れ | 開始前対応としてCHECKと共通修正、数値/文字列/引用DEFAULT変異で検証 |
| P2 / R01原因保持 | 非SQL主例外の後、SqliteDatabaseのrollbackが非SQL例外を返すと主例外を隠す。終了失敗が重なると診断で元原因を追えない | 原因保全契約に合わせ今回補修。Verifier/CLI/Preparationの三重失敗で検証。開始前の原因保持要件も満たす |
| P2 / 既知S53-R03 | 不正空パスとLifecycle競合がLOCK_UNAVAILABLE/cause=NONE。停止はするが正式起動分類が不足 | failure診断は今回保持。正式S00/永続FAILED等の分類は05-4の既存担当範囲。05-4着手を妨げないが、正式利用許可を実装するまでに工程/原因を接続する |

native close/ストレージ故障・電源断そのものの実測、Ubuntu/Linux/他FS、実ブラウザ/実機/実戦/CI・配布オフラインの再検証は今回未実施。close/status/rollbackはテスト専用JDBC proxyで注入し、JVM強制終了とOSロック排他は実子プロセスで確認する。従来C-12/C-13の後続工程残件は維持し、全76条件/207設計ケースの受け入れ完了とはしない。

### R-8. 最終確定結果・保全・解決判定

最終ソースのoffline Maven clean verifyは2026-12-08 14:46:50 JSTにBUILD SUCCESS、exit0。**19クラス405件、Failures0、Errors0、Skipped0**。旧レビュー時の18クラス365件に対し、R01の25件とR02の15件だけを追加した。旧クラスの実行数をfinal-tests.jsonとレビュー時test-results.jsonで照合し、減少/消失なしを確認した（final-totals.jsonのExistingClassCountsMaintained=true）。既存テストの削除・無効化・緩和なし。

| 検証 | 最終結果 | R証拠領域のログ・保存先 |
|---|---|---|
| Maven全回帰・JAR構築 | 405件すべて成功、exit0 | final4-maven.log、final4-maven-exit.txt、final-tests.json、final-totals.json、final-reports/。実生成JARはtarget/hanaawase-1.0.0.jar |
| Phase1単独build.ps1 -Verify | 厳格コンパイル成功、62＋7,778＋164＝8,004項目成功、exit0 | final-phase1.log、final-phase1-exit.txt。MavenのPhase1RegressionTest3件内でも全検証成功。8,004をJUnit件数へ二重加算しない |
| S53-R01新規 | 25件すべて成功。SQL/非SQL/三重失敗、status例外/false、構成途中/利用中/終了、一時/正式ロック、CLI、別JVM、強制終了、データ保全 | final4-maven.logのConnectionCleanupRegressionTest、final-reports/、cleanup/run-*/worker.log |
| S53-R02新規 | 15件すべて成功。検証クラス全体は既存51＋追加15＝66件成功 | final4-maven.logのDatabaseVerifierTest、final-reports/、既存B検証領域のvalidation/run-* |
| DB準備/固定接続/終了統合 | DatabasePreparationTest26、ExistingDatabaseConnectionsTest2、LifecycleUpdateTest5、ValidatedDatabaseUpdateTest1すべて成功 | final4-maven.log、final-reports/、既存C準備領域 |
| 共通OSロック/実Web別JVM | ProcessLocksTest10、WebLifecycleProcessTest11すべて成功。CLI全更新の競合拒否、読取り/別DB、正常/例外/強制終了を維持 | final4-maven.log、final-reports/、既存A/Cの専用process領域 |
| STEP05-1/05-2 | WebFoundationTest10、WebConfigTest1、Coordinator31、draft48、DB更新55＋MVC4、各HTTP1等、旧クラス全件成功 | final-tests.json、final4-maven.log、final-reports/。正当CSRFでも本番更新503、recoveryRequired停止を維持 |
| Node既存全検証 | データ48枚/264点・正常4・不正12・役41、スキーマ12項目、両exit0 | node-prepare.log、final-node-data.log、final-node-schema.log、node-exits.txt。既存Nodeと未変更スクリプトの隔離ミラーを使用 |
| 元レビューProbe | 同一コード・同一条件でP1両件の解消、SQL実動作と非変更を最終ソースでも再確認 | original-probe-before.log、original-probe-final.log（original-probe-after.logは補修途中の成功記録） |
| 保護対象 | 前後一致、MATCH | protection.ps1、protected-before.json、protected-after.json、protection-comparison.txt |
| Git差分検査 | diff --check成功。LF→CRLF予告のみ | diff-check.log、diff-check-exit.txt。commit/push/reset/cleanなし（Maven cleanのみ実施） |

実DB`db/hanafuda_cards.db`は前後とも102400 bytes、更新UTC `2026-11-26T07:29:41.1323964Z`、SHA-256 **A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE**。実DBのjournal/WAL/SHM/lockは前後とも不存在。実利用homeの`.hanaawase`と`.hanaawase-lifecycle.lock`も前後とも不存在。DDL2件とCSVはhash/サイズ/mtime不変。既存バックアップへの操作なし。検証書込みは隔離したbuild/target内の専用DB・home・tmpに限定した。新規/変更ファイルはR-5の一覧、生成先はR-1/R-8のとおりで、削除なし。

| 判定対象 | 改訂判定・根拠 |
|---|---|
| S53-R01 | **解決**。非SQL主例外でも終了未確認を伝達し、接続/原因/必要なOSロックを保持する。未確認状態のコールバック受付と通常接続を拒否。接続終了の確認後だけ逆順解放。元Probe・追加25件・既存全回帰で確認 |
| S53-R02 | **解決**。引用数値CHECK/DEFAULTを正常と判定せず、種別/文脈/文字列内容を保持。未証明の差は拒否。レビュー異常/正常DBの検証と実SQL、追加15件・既存全回帰で確認 |
| STEP05-3改訂総合 | **承認済みWindows/JDK21/NTFSの基盤範囲で完了**。P1両件と同種経路を補修し、既存365件と安全契約・データ保全を維持。R-7の未実施範囲を全体合格へ拡張しない |
| STEP05-4-Aへの進行可否 | **開始可能**。直接の阻害要因だったP1両件が解消し、全回帰・保護記録が正常。既知P2 S53-R03の正式状態分類は05-4の責務として引継ぐ。準備済み証明だけをREADY/業務許可にしない既存境界を維持する |

本補修範囲に未解決のP1/回帰不合格はない。STEP05-4-A・DatabaseUsageRegistry・正式READY/FAILED・自動作成・本番更新の先行実装なし。結果を報告して本作業を終了し、STEP05-4-Aへ自動的に進まない。
