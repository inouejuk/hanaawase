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
