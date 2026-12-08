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
