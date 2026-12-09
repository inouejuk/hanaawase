# Phase2 最新状態

工程終了時に本書を上書き更新する。進捗・申し送り・証拠の索引として使い、履歴は成果報告書に残す。仕様の正本は承認済みの採用ルール・要件・設計・テストケースである。過去報告書の「未実装」「次工程」はその報告時点の記述として読む。

## 1. 基準情報

| 項目 | 最新の確認内容 |
|---|---|
| 最終更新日 | 2026-12-09（日本時間）。B完了。最終全回帰510件成功、S54B-R01は承認済みの厳密確認で解決 |
| ブランチ・基準コミット | `main` / `2093c3c51c759079374eb5ccc9df878faf906586`（STEP05-4-Aと文書管理整理を含む） |
| 作業ツリー | B開始時clean。現在はBの未コミット実装・テスト・文書差分あり。commit/push/reset・ステージ操作なし |
| 現在の到達工程 | **STEP05-4-Bまで完了（判定基盤）**。STEP05全体・MVPは未完了 |
| 次の着手工程 | **STEP05-4-C**。Bの担当範囲は合格。C以降は未着手 |
| 対応範囲 | 検証済み基盤はWindows / JDK21。DBの新規公開・管理記録の原子的保存は既定Windows provider・ローカルNTFSの承認済み範囲。Linux新規公開は未対応で拒否。Linux既存DB利用等は未検証 |
| 主要実行環境 | Java21、Spring Boot4.0.10、SQLite JDBC3.50.3.0、現行DB `user_version=1`・8テーブル。既存検証実測はTemurin21.0.12.1、Maven3.10.1、Node22.13.0。CLIのJackson2.21.4とWebのJackson3系を分離（pom.xml、05-1結果§3） |
| Web・開発配置 | `127.0.0.1:8080/startup`。ローカルMavenは`.mvn/wrapper/bin/mvn.cmd`（正式Wrapper未導入）、依存キャッシュ`build/ci-m2`、生成物`build/`・`target/`。実行方法は[README](README.txt) |

基準の確認資料：[文書整理結果](phase2-document-maintenance-results.md)、[STEP05-4結果](phase2-step05-4-results.md) A-7。OS製品名の観測差など、未確定の環境情報はP2-V05に保持する。

## 2. 開発進捗

「完了」は表に示す担当範囲の完了を指す。基盤部分の成功を、76受け入れ条件・207設計ケース全体の合格へ換算しない。工程分担と依存順の正本は[システム設計](phase2-design.md)14.3～14.5。

| 工程 | 状態 | 到達範囲・残る境界 |
|---|---|---|
| STEP01 要件定義 | 完了（設計文書） | phase2-requirements.md。機能受け入れは後続 |
| STEP02 画面設計 | 完了（設計文書） | phase2-screen-design.md。業務画面実装は後続 |
| STEP03 システム設計 | 完了（設計文書） | phase2-design.md。各工程で承認済み契約へ接続 |
| STEP04 テストケース作成 | 完了（テスト設計） | 76条件・207設計ケースを維持。全件受け入れ完了ではない |
| STEP05 アプリ基盤全体 | 進行中 | 以下の細分化を維持 |
| 05-1 Spring Boot導入・ブラウザ表示 | 完了（基盤） | S00表示・HTTP安全対策。通常Web利用は不可 |
| 05-2-A Phase1接続・回帰 | 完了（基盤） | 既存計算・保存・CLIの接続／回帰 |
| 05-2-B 共通更新制御・操作セッション | 完了（基盤） | 単一所有・期限・非待機受付 |
| 05-2-C NEW/EDIT・フォーム・トークン | 完了（基盤） | 共通枠・改訂・世代・発行／失効 |
| 05-2-D DB更新結果・異常系・統合 | 完了（基盤） | COMMIT観測・記録・反映・UNKNOWN停止。実業務接続は06～09 |
| 05-3-A パス・共通OSロック | 完了（Windows基盤） | Web/CLI・別JVM排他、読取り専用、リンク検査 |
| 05-3-B 既存DB検証・安全な接続 | 完了（基盤） | version1・8表・マスタ・保存データ・固定証明 |
| 05-3-C DB準備・Lifecycle接続 | 完了（承認済みWindows範囲） | 一時DB準備・検証・非置換公開・終了管理。正式許可は05-4 |
| 05-3-R 重大不具合補修 | 完了 | S53-R01・R02解決。R03の判定情報は05-4-Bで解決、表示接続はD |
| 05-4-A 利用管理記録 | **完了（記録基盤）** | 保存・読取り・履歴・障害保全。起動許可への接続は後続 |
| 05-4-B DB状態分類・起動判定 | **完了（判定基盤）** | 6分類・候補・原因・再照合、担当68件を含む全510件成功。正式許可・作成・READYはC/D |
| 05-4-C 正式DB作成・状態遷移・中断保護 | 未着手 | 正式許可・INITIALIZING事前保存・事後記録 |
| 05-4-D S00・ReadinessGuard・統合検証 | 未着手 | 正式READY・全通常操作のガード・永続／メモリFAILED分離 |
| 05-5 バックアップ・復元・復旧 | 未着手 | 専用2コマンド・正式登録・履歴・冪等性。手動保全手順は既存 |
| 05-6 JAR化・オフライン・CI検証 | 未着手 | 正式基盤の配布検証。既存JARの部分スモークと区別 |
| STEP06 プレイヤー管理・試合開始 | 未着手（Web業務） | Phase1の既存機能と共通基盤を接続 |
| STEP07 取り札入力・検証・確認 | 未着手（Web業務） | A/B入力・C補集合・月別・段階・確認・D04 |
| STEP08 得点計算・保存・結果表示 | 未着手（Web業務） | 同一TX・結果管理・保存後反映 |
| STEP09 ゲーム管理 | 未着手（Web業務） | 履歴・累計・修正・削除・再開・代打・復帰 |
| STEP10 総合テスト・MVP完成 | 未着手 | 最終版の全体受け入れ・実機／実戦・配布再確認 |

## 3. 実装済み機能と現在の制限

| 領域・主要クラス | 実装済み範囲と現在の利用制限 |
|---|---|
| Phase1：RoundCalculator / RoundJsonReader / GameService / SqliteDatabase / Main | 16役・4例外・得点、厳密JSON、保存／修正／削除・再開・代打・固定名・枠別集計・個人成績・CLIを維持。[利用ガイド](phase1-guide.md)のCLIが利用可能。Phase2月別入力制約を計算fixtureやCLIへ遡及適用しない |
| Spring Boot：WebApplication / WebConfig / SecurityConfig | MVC・Thymeleaf・CSRF・Cookie・Host/Origin保護、ループバック限定、共通エラー。S00とCSS、読取り専用の操作状況／回復案内GETがある |
| UpdateCoordinator / OperationSession | 全状態更新のtryLock・最大1件・後続即時拒否。HTTPセッションと独立した単一所有／Clock／30分期限、改訂・世代・一体公開。業務HTTP入口は未接続 |
| RoundDraftService / DraftStore / FormStore / OperationTokens / OperationStore | NEW1・EDIT1、入力保持・編集分離・発行／消費／失効、実行中1件＋直近終了1件、同一再送・異内容拒否、手動照会。メモリ管理で、再起動後に未確定入力／記録を復元しない |
| JdbcUpdateTransactionと結果反映 | 同期TXのCOMMIT／rollback／close観測、結果記録後の反映。ROLLED_BACKは入力保持、UNKNOWN・反映失敗はrecoveryRequiredで更新停止。同一プロセス内解除なし。実GameService業務の同一Connection抽出はP2-H05 |
| DatabasePaths / LifecycleProcessLock / DatabaseProcessLock | 共通正規化・非作成の選択・ハードリンク拒否、Lifecycle→DB→通常更新Coordinator→SQLite。CLI全更新にDBロック、7読取りはmode=ro。外部SQLiteツールの直接更新は協調排他を迂回できるため、稼働中の外部更新・リンク／移動／置換は禁止（利用ガイド「DBとロックファイル…」、設計12.1.1） |
| DatabaseVerifier / DatabaseSchema / ExistingDatabaseConnections / ValidatedDatabase | version1・8表・制約・48枚／264点・物理／論理／保存再計算検証。安全な固定接続・元ロックスコープと結び付く証明。検証成功は正式READYの許可を代行しない |
| DatabasePreparation / DatabaseResources / DatabasePublisher / ApplicationLifecycle | 一時DB準備・全検証・非置換公開・終了管理の既存基盤を維持。本番は正式CreationAuthority未供給。Bは判定を接続し、DB/記録を作らず、必要なロック用領域だけを準備する。未確認closeは元原因と必要なロックを保持して停止 |
| DatabaseStartupDecision / ProcessLockConflictException | Lifecycle取得後の作成前状態、明示→記録→既定の選択、両ロック後と検証後の再照合、6分類・候補・Stage/Reasonを実装。外部の記録参照DB/backup/資料も観測。Cへの結果は元ロック・対象・Snapshot/証拠に束縛する。候補は作成/利用許可を与えない |
| DatabaseUsageRecord / RegistryCodec / DatabaseUsageRegistry | 固定homeの`.hanaawase/config/database-state.json`、形式版1、4保存状態、追記履歴、厳密JSON、原子的保存・旧記録/intent等の保全。Bから読取りを接続済み。正式保存・状態遷移許可はC以降 |
| Web画面・許可状態 | S00はDB未準備。業務GETはS00へ誘導、CSRF欠落／不正の更新は403、正当CSRFでも本番更新は503。S01～S13の業務機能・通常操作セッション開始画面等は利用不可。test-only URLは本番JARへ含めない |
| 正式READY・自動作成・復旧 | 正式READY/ReadinessGuard、初回DB自動作成、永続FAILEDの正式接続、retry-initialization / repair-registryは未実装。管理記録のREADY値・準備済み証明だけでWeb利用を解禁しない。手動バックアップ／別パス復元の既存ガイドと専用コマンドを区別する |

## 4. 未解決事項・申し送り

優先度は担当工程での重要度。後続予定の安全機能は現工程の実装不合格とは区別する。表の解決条件を満たすまでは解決済みに更新しない。参照略記：**R1**＝[05-1結果](phase2-step05-1-results.md)、**R2**＝[05-2結果](phase2-step05-2-results.md)、**R3**＝[05-3結果](phase2-step05-3-results.md)、**R4**＝[05-4結果](phase2-step05-4-results.md)、**設計**＝[システム設計](phase2-design.md)。

### 4.1 重要な未解決・後続実装

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-H02 | P1・後続予定 | 正式作成・状態遷移・異常中断保護 | 05-4-C | 正式許可＋INITIALIZING保存成功後だけPreparationへ進み、事後記録成功を確認。保存成否不明・公開後失敗はDB/資料を保持し停止。検証前に現在DBを切替えない | 設計12.2～12.3、R3 C-13、R4 A-6 |
| P2-H03 | P1・後続予定 | 正式ReadinessGuard・S00・READYとFAILEDの接続 | 05-4-D | 読取り／表示準備／更新を含む全通常操作に正式ガード。ロック失敗時のメモリFAILEDと永続FAILEDを分離。recoveryRequiredやclose未確認をREADYで解除しない | 設計12.2/14.3.4、R3 C-13/R-3、R4 A-6 |
| P2-H04 | P1・後続予定 | 明示再試行・記録修復・現行版backup復元先登録 | 05-5、05-6/10で再検証 | 2専用コマンド、元失敗ID／新復旧ID・保存資料照合、未使用先への復元、物理／論理検証、履歴保持・冪等性・中断保全。通常起動の自動修復や版0移行は追加しない | 設計12.2.2/12.4、利用ガイド「DBの手動バックアップと復元」、R3 C-13、R4 A-6 |
| P2-H05 | P1・後続予定 | GameService公開メソッドの独自Connection/TXとWeb共通結果観測の境界 | 06～09の各業務 | 設計9.2のConnection引数付き処理を抽出し、比較・検証・更新・必要なnextBaseSnapshotを同一Connection/TXに集約。独自TXラップ禁止。commit/記録後反映、rollback入力保持、UNKNOWN停止を実業務DBで検証 | R2 D-3/D-10項目2/R-2、R3 B-13/C-13、設計9.2～9.3 |
| P2-H06 | P2・後続予定 | 各業務入口・Mapper／指紋・D04・月別／段階・照会先の具体接続 | 06～09 | サーバー正規化／対象照合、baseSnapshot・実結果ID/ReturnContextをクライアント任せにしない。S01全人物／選択保持、S09/10/13導線、直接POST・異内容再送・12連続保存・全業務障害／停止中非発行を結合検証 | R2 D-10項目3～6/R-4、設計14.4～14.5、テストP2-C01～30/48～54/59～69/73～76 |

### 4.2 未検証・制限・その他の参照先

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・未検証／対応制限 | Linux/Ubuntu実行、配布先fsutil・unix:nlink、FS/provider | 05-6、10 | 対象OS/JDK/権限で既存DB・排他・終了を検証。Linux新規公開／非対応FSは承認済みの拒否を確認。対応拡張は別途承認が必要 | R3 A§3/B-12/C-12/R-7、R4 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | R3 B-12/C-12/R-7、R4 A-3/A-6 |
| P2-V03 | P2・未検証 | 正式Wrapper検討・Playwright/固定browser、CI結果、配布JAR・新規clone・他PC・オフライン・再起動 | 05-6基盤、10最終版 | 対象SHA/差分・CI URL/artifact・依存/browser版/hash・同梱資源・作業dir変更・旧POST拒否・専用コマンド・物理通信遮断を確認。既存Ubuntu CIはMaven/Phase1のみでNode/browser未組込。ローカル成功からCIを推定しない | R1 §10/12、R2 E-8/D-10/R-3/R-5、R3 C-13、設計13/14.3.6 |
| P2-V04 | P2・未検証 | 新画面の実ブラウザ、200%/通常画面・モバイル・2PC・性能・実物札／実戦／手計算 | 06～09、10（基盤再確認05-6） | 各業務完成時の実browser・最終版代表結合を確認。画像48枚/同等候補の5条件、実物責任、性能20値/p95/最大も設計どおり記録。HTTP/MockMvcや旧S00画像で代替しない | R1 §8/10、R2 D-8/R-4、テスト第2/5章・P2-C31～39/70～72、設計13 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | R1 §3/10、R2 R-4、テスト第2章 |
| P2-M01 | P3・説明整理残件 | SQL冒頭cards-only/版0コメント、既存名称と設計14.6の当時計画 | 05-6の資源・説明確認 | 現行文書のversion1/6分類・新規準備限定を維持。後続でコメント整理が必要ならDDL処理・二重適用拒否・回帰期待を変更しない。今回SQLは変更禁止 | 設計14.6、db/migrations/001_add_game_tables.sql冒頭、db/verify-schema.mjs冒頭 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | R2 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | R2 A-9/E-3/E-8、R4 A-5、AGENTS.md |

R2 D-8の207ID別「当時の確認範囲／後続範囲」とR-4、R3 C-13、R4 A-6はこの表へ統合した残条件の詳細索引として保持する。新たな厳密1対1の自動テスト対応表・全バイト破損／native競合位置の網羅は未作成／未実施（R2 R-4、R3 B-12/C-12）。必要な担当層の証拠対応を05-6・06～10で補い、広いケース群対応だけで全体合格としない。

### 4.3 解決済み・完了した申し送り

| 管理ID | 優先度・状態 | 内容・解決根拠 | 担当工程・確認箇所 |
|---|---|---|---|
| S54B-R01 | P1・解決済み | 明示承認後、起動後の領域不存在期待をロック用2ディレクトリ＋隣接lockだけの完全一致へ更新。DB/記録/一時DB非作成・作成前状態・未許可/更新拒否・元ロック保持を検証。既存26件を維持し全回帰合格 | 05-4-B、R4 B-10、approval-resolution.md、final4-full-reports/ |
| P2-H01 | P1・判定基盤完了 | 作成前状態と記録、両ロック前後/検証後の再照合と6分類を接続。担当68件を含む全510件成功。正式許可・作成・READYはP2-H02/03 | 05-4-B、設計12.2.1.2、R4 B-2/B-8/B-10 |
| S53-R01 | P1・解決済み | 非SQL例外／重複失敗／close未確認時の原因・接続・必要なOSロックを保持し、追加受付を拒否。元Probe＋追加25件で再現解消、終了後取得を検証 | 05-3-R、R3 R-2/R-3/R-8、ConnectionCleanupRegressionTest |
| S53-R02 | P1・解決済み | CHECK/DEFAULT正規化が引用数値等を同一視する問題を修正。種別・文脈・文字列を保持し、未証明差を拒否。追加15件と元Probeで確認 | 05-3-R、R3 R-2/R-4/R-8、DatabaseVerifierTest |
| S53-R03 | P2・判定情報修正済み | 空パスをPATH_SELECTION/INVALID_CONFIGURATION・INVALID_PATH、Lifecycle競合をLIFECYCLE_LOCK/LIFECYCLE_CONFLICT・LOCK_REQUIREDとして保持し、実行ケースで確認。Dの正式S00/FAILED接続はP2-H03に残す | 05-4-B、R4 B-2/B-5、S54B-12 |
| P2-R01 | P2・基盤完了 | R1 §12、R2 A→B/C/Dの所有・期限・NEW/EDIT・token・記録は実装済み。R2 D-11のOSロック・固定接続・Lifecycle/終了基盤も05-3-Rまでで接続済み。業務接続・正式起動はP2-H群に残す | R2 R-2/R-4、R3 C-13/R-8、R4 A-7 |
| P2-D01 | P3・文書修正済み | CSRF前段必須→共通入口で所有・token・期限等という順序を明記。実装・保護要件は変更なし | 今回、設計6.1.1/7.2・要件6.4、R2 D-10項目1/R-3 |
| P2-D02 | P3・文書整合済み | A/B/C＝seat1/2/3、回戦番号固定親と実担当者の関係を採用ルールで明確化。version1/8表・起動6分類を再確認。旧版移行の有効仕様はない | 今回、採用ルール§2、Phase1要件P-05/7.1・機能F-09、Phase2要件P2-F08/設計12.2.1。SQL表現残件はP2-M01 |
| P2-D03 | P3・文書修正済み | 古い次工程・全件未実施・Phase2基盤全体未実装という表記を歴史時点と区別。進捗の参照先と共通作業／報告規則を一本化 | 今回、README・AGENTS・Phase2各文書冒頭・Phase1利用ガイドのバックアップ対象表 |

## 5. 最新の検証結果

対象は基準HEAD `2093c3c51c759079374eb5ccc9df878faf906586`＋Bの未コミット差分。**最終Maven全回帰は21クラス510件成功、Failures/Errors/Skipped各0。B担当68件と既存20クラス442件を含む。** 初回不合格と中断の履歴は成果報告書B-5/B-7/B-9、最終結果はB-10を参照する。

| 実施日時（JST） | 検証・確定結果 | 証拠・対象の注意 |
|---|---|---|
| 2026-12-09 13:05:09完了 | Maven offline clean verify：**510件成功、Failures/Errors/Skipped各0、BUILD SUCCESS・exit0、JAR生成成功** | final4-maven.log・final4-maven-exit.txt・final4-maven-summary.json、final4-full-tests.json・final4-full-totals.json・final4-full-reports/。既存20クラスの実行数を維持 |
| 同全回帰内 | B担当68件、S53-R01終了25件・DB検証66件・Registry37件・OSロック10件・実Web起動/終了11件、既存更新/CSRF等成功 | final4-full-reports/。実子JVM競合、元原因/必要なロック保持、状態変化・判定流用拒否を含む |
| 2026-12-09 13:06:52完了 | Phase1単独：Java21厳格コンパイルと**8,004項目成功・exit0** | phase1-final.log・phase1-final-exit.txt・phase1-final-summary.json。Maven完了後に実行。JUnitへ二重加算しない |
| 2026-12-09 11:32頃（再開前） | Node：48枚/264点・正常4/不正12/役41、スキーマ12項目成功、両exit0 | node-data.log・node-schema.log・node-exits.json。隔離ミラー。今回再実行なし |
| 2026-12-09 11:51頃（再開前） | 本番変更5クラス：Java21 -Xlint:all -Werror成功・exit0 | lint-isolated.log・lint-isolated-exits.json。以後Java実装変更なし、今回再実行なし |
| 今回再開後 | 保全・ソース・文書の最終確認 | source-final4-before.json・source-final-tested.json・final-checks.json、protected-resume-before.json・protected-after.json・protection-comparison.txt。76条件/207ケース・工程表・旧A原文を維持、実データ不変、diff --check成功 |

証拠の共通接頭辞は`build/phase2-verification/step05-4-B/`。11:46:23完了の初回506件中1件不合格はS54B-R01。明示承認後のfinal2はDatabaseVerifierTest中に中断し、final2-maven.logとinterrupted-final2-reports/に保存。再開後のfinal3は全510件成功したが、記録用PowerShellが既存stderr警告で終了し、Maven自身の終了コードと後半ログを取得できなかった（final3-capture-issue.md・final3-full-reports/）。記録方法を補修し、同じJava/テストソースをfinal4として再実行して完了と終了コードを取得した。中断・証拠不足をMaven成功へ置き換えていない。

実利用DBのSHA-256は`A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE`、102400 bytes、mtime UTC `2026-11-26T07:29:41.1323964Z`で不変。副ファイル・DB lock・実利用homeの管理領域/Lifecycle lockは不存在、DDL2点・札CSV不変。既存backupへの操作なし。

今回追加の実JAR HTTPスモーク・実ブラウザ・正式CI/配布・実機/実戦は未実施。全回帰の実Web試験や過去AのHTTP確認を代替合格とせず、4.2の担当と解決条件を維持する。

## 6. 次工程

**STEP05-4-Bは完了。次はSTEP05-4-C（未着手）。** S54B-R01は明示承認されたテスト契約と最終全回帰で解決した。今回の再開はBの検証と報告で終了する。

- CはAGENTS・本書・R4 B-8/B-10、設計12.2/12.3/14.3.4と関連ケースを確認する。05-4-A→B→C→Dの分割、76条件/207ケース、既存8表/札/計算・安全要件を維持する。
- 元の判定・両ロック・対象で`checkCurrent`を通し、同じRegistry/Snapshotから正式許可＋INITIALIZING保存のSAVED確認後だけPreparationへ進む。保存前B判定をCの保存後へ流用しない。正常な未管理version1 DBは全検証済み登録候補として扱う。
- Cの担当は正式作成/成功記録・中断/失敗保全（P2-H02）。READY/ReadinessGuard・S00はD（P2-H03）、復旧は05-5（P2-H04）。本番503・recoveryRequiredと終了未確認時の元原因/必要なロック保持を維持する。
