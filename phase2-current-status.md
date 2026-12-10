# Phase2 最新状態

工程終了時に本書を上書き更新する。進捗・申し送り・証拠の索引として使い、履歴は成果報告書に残す。仕様の正本は承認済みの採用ルール・要件・設計・テストケースである。過去報告書の「未実装」「次工程」はその報告時点の記述として読む。

## 1. 基準情報

| 項目 | 最新の確認内容 |
|---|---|
| 最終更新日 | 2026-12-10（日本時間）。Windows実機のオフライン検証に合格し、STEP05-6を完了。[成果報告](phase2-step05-6-results.md) |
| ブランチ・基準コミット | `main` / `bc9c0f13c26c02c5744f14fd6957223d68240e0e`（STEP05-5を含む） |
| 作業ツリー | STEP05-6の配布資源・テスト・CI・文書の未コミット差分。検証用ブランチ`codex/step05-6-ci`の`21c85e2`でCI成功 |
| 現在の到達工程 | **STEP05-6まで完了** |
| 次の着手工程 | **STEP06 プレイヤー管理・試合開始** |
| 対応範囲 | Webの正式READYとDBの新規公開・管理記録の原子的保存は、Windows / JDK21・既定Windows provider・ローカルNTFSの承認済み範囲。Ubuntu 24.04ではCLI回帰・ロック・配布JARからのS00安全停止を確認 |
| 主要実行環境 | Java21、Spring Boot4.0.10、SQLite JDBC3.50.3.0、現行DB `user_version=1`・8テーブル。05-5の実測はTemurin21.0.13.1、Maven3.9.11、Node22.22.0、SQLite CLI3.55.0。CLIのJackson2.21.4とWebのJackson3系を分離 |
| Web・開発配置 | `127.0.0.1:8080/startup`。Maven Wrapper 3.3.4 / Maven 3.9.11、05-6のツールは`build/step05-6-tools/`、依存キャッシュは`build/ci-m2`、生成物は`build/`・`target/`。[README](README.txt) |

基準の確認資料：[文書整理結果](phase2-document-maintenance-results.md)、[STEP05-4結果](phase2-step05-4-results.md) A-7。OS製品名の観測差など、未確定の環境情報はP2-V05に保持する。

## 2. 開発進捗

「完了」は表に示す担当範囲の完了を指す。基盤部分の成功を、76受け入れ条件・207設計ケース全体の合格へ換算しない。工程分担と依存順の正本は[システム設計](phase2-design.md)14.3～14.5。

| 工程 | 状態 | 到達範囲・残る境界 |
|---|---|---|
| STEP01 要件定義 | 完了（設計文書） | phase2-requirements.md。機能受け入れは後続 |
| STEP02 画面設計 | 完了（設計文書） | phase2-screen-design.md。業務画面実装は後続 |
| STEP03 システム設計 | 完了（設計文書） | phase2-design.md。各工程で承認済み契約へ接続 |
| STEP04 テストケース作成 | 完了（テスト設計） | 76条件・207設計ケースを維持。全件受け入れ完了ではない |
| STEP05 アプリ基盤全体 | 完了（基盤） | 05-1～05-6の基盤をSTEP06以降へ引き継ぐ |
| 05-1 Spring Boot導入・ブラウザ表示 | 完了（基盤） | 基本HTTP安全対策を維持。正式S00/起動許可は05-4-Dで接続 |
| 05-2-A Phase1接続・回帰 | 完了（基盤） | 既存計算・保存・CLIの接続／回帰 |
| 05-2-B 共通更新制御・操作セッション | 完了（基盤） | 単一所有・期限・非待機受付 |
| 05-2-C NEW/EDIT・フォーム・トークン | 完了（基盤） | 共通枠・改訂・世代・発行／失効 |
| 05-2-D DB更新結果・異常系・統合 | 完了（基盤） | COMMIT観測・記録・反映・UNKNOWN停止。実業務接続は06～09 |
| 05-3-A パス・共通OSロック | 完了（Windows基盤） | Web/CLI・別JVM排他、読取り専用、リンク検査 |
| 05-3-B 既存DB検証・安全な接続 | 完了（基盤） | version1・8表・マスタ・保存データ・固定証明 |
| 05-3-C DB準備・Lifecycle接続 | 完了（承認済みWindows範囲） | 一時DB準備・検証・非置換公開・終了管理。正式許可は05-4 |
| 05-3-R 重大不具合補修 | 完了 | R01/R02維持、R03は05-4-B/Dで原因分類/表示まで解決。固定証明closeの追加保持不足S54D-R01もDで解決 |
| 05-4-A 利用管理記録 | **完了（記録基盤）** | 保存/読取り/履歴/失敗保全を正式Web起動へ接続済み |
| 05-4-B DB状態分類・起動判定 | **完了（判定基盤）** | 6分類・候補・原因・再照合をCの許可/保存とDのS00/正式利用制御へ接続済み |
| 05-4-C 正式DB作成・状態遷移・中断保護 | **完了（内部準備）** | 正式Authority・開始/成功/FAILED保存、既存登録、異常保全と7同期点の実子JVM中断保護。担当49件成功 |
| 05-4-D S00・ReadinessGuard・統合検証 | **完了（Web統合基盤）** | HTTP後の単一管理起動、正式READY・共通Guard・S00原因表示・drain・実Web/別JVM/実headlessブラウザ。D49件を含む全608件成功 |
| 05-5 バックアップ・復元・復旧 | **完了（Windows基盤）** | 専用2コマンド、現行版DBの保全・正式登録、履歴・冪等性・中断保護、利用ガイド |
| 05-6 JAR化・オフライン・CI検証 | 完了（基盤） | 配布JAR、Windows／Ubuntu CI、Ubuntuループバック、Windows実機の通信切断時の起動・保存・再起動に合格 |
| STEP06 プレイヤー管理・試合開始 | 未着手（Web業務） | Phase1の既存機能と共通基盤を接続 |
| STEP07 取り札入力・検証・確認 | 未着手（Web業務） | A/B入力・C補集合・月別・段階・確認・D04 |
| STEP08 得点計算・保存・結果表示 | 未着手（Web業務） | 同一TX・結果管理・保存後反映 |
| STEP09 ゲーム管理 | 未着手（Web業務） | 履歴・累計・修正・削除・再開・代打・復帰 |
| STEP10 総合テスト・MVP完成 | 未着手 | 最終版の全体受け入れ・実機／実戦・配布再確認 |

## 3. 実装済み機能と現在の制限

| 領域・主要クラス | 実装済み範囲と現在の利用制限 |
|---|---|
| Phase1：RoundCalculator / RoundJsonReader / GameService / SqliteDatabase / Main | 16役・4例外・得点、厳密JSON、保存／修正／削除・再開・代打・固定名・枠別集計・個人成績・CLIを維持。[利用ガイド](phase1-guide.md)のCLIが利用可能。Phase2月別入力制約を計算fixtureやCLIへ遡及適用しない |
| Spring Boot：WebApplication / WebConfig / SecurityConfig / ReadinessConfig | MVC/Thymeleaf・CSRF前段403・Cookie/Host/Origin/loopback保護を維持。HTTP待受け後に一度だけA～Cを実行。通常GETは正式Guard、未実装更新はREADYでも503 |
| UpdateCoordinator / OperationSession | 全状態更新のtryLock・最大1件・後続即時拒否。HTTPセッションと独立した単一所有／Clock／30分期限、改訂・世代・一体公開。業務HTTP入口は未接続 |
| RoundDraftService / DraftStore / FormStore / OperationTokens / OperationStore | NEW1・EDIT1、入力保持・編集分離・発行／消費／失効、実行中1件＋直近終了1件、同一再送・異内容拒否、手動照会。メモリ管理で、再起動後に未確定入力／記録を復元しない |
| JdbcUpdateTransactionと結果反映 | 同期TXのCOMMIT／rollback／close観測、結果記録後の反映。ROLLED_BACKは入力保持、UNKNOWN・反映失敗はrecoveryRequiredで更新停止。同一プロセス内解除なし。実GameService業務の同一Connection抽出はP2-H05 |
| DatabasePaths / LifecycleProcessLock / DatabaseProcessLock | 共通正規化・非作成の選択・ハードリンク拒否、Lifecycle→DB→通常更新Coordinator→SQLite。CLI全更新にDBロック、7読取りはmode=ro。外部SQLiteツールの直接更新は協調排他を迂回できるため、稼働中の外部更新・リンク／移動／置換は禁止（利用ガイド「DBとロックファイル…」、設計12.1.1） |
| DatabaseVerifier / DatabaseSchema / ExistingDatabaseConnections / ValidatedDatabase | version1・8表・制約・48枚／264点・物理／論理／保存再計算検証。安全な固定接続・元ロックスコープと結び付く証明。検証成功は正式READYの許可を代行しない |
| DatabasePreparation / DatabaseResources / DatabasePublisher / ApplicationLifecycle / DatabaseUsagePreparation | 正式Authority/INITIALIZING保存→一時準備/全検証/非置換公開/正式再検証→成功保存を実Web起動へ接続。B/C実行中もS00照会可。停止は処理/接続終了を待ち、未確認closeの元原因/参照/必要なロックを保持 |
| DatabaseStartupDecision / ProcessLockConflictException | Lifecycle取得後の作成前状態、明示→記録→既定の選択、両ロック後と検証後の再照合、6分類・候補・Stage/Reasonを実装。外部の記録参照DB/backup/資料も観測。Cへの結果は元ロック・対象・Snapshot/証拠に束縛する。候補は作成/利用許可を与えない |
| DatabaseUsageRecord / RegistryCodec / DatabaseUsageRegistry | 固定homeの`.hanaawase/config/database-state.json`、形式版1、4保存状態、追記履歴、厳密JSON、原子的保存と旧記録・intent等の保全。通常起動の記録保存と明示復旧に使用 |
| Web画面・許可状態 | S00はSTARTING/INITIALIZING/VALIDATING/READY/FAILEDと原因別案内を正式表示。通常GETはREADY前S00へ、CSRF不正更新403・未実装更新503。ReadinessGuardは固定証明/元両ロック/成功記録等を確認し、読取りと更新準備を区別。S01～S13の業務画面/SQLは未実装 |
| 正式READY・自動作成・復旧 | 初回自動作成・既存登録・正式READYとReadinessGuardをWebで使用。recoveryRequiredは独立して全更新を停止。専用のretry-initializationとrepair-registryはオフライン実行し、成功後は通常起動で改めて検証する |

## 4. 未解決事項・申し送り

優先度は担当工程での重要度。後続予定の安全機能は現工程の実装不合格とは区別する。表の解決条件を満たすまでは解決済みに更新しない。参照略記：**R1**＝[05-1結果](phase2-step05-1-results.md)、**R2**＝[05-2結果](phase2-step05-2-results.md)、**R3**＝[05-3結果](phase2-step05-3-results.md)、**R4**＝[05-4結果](phase2-step05-4-results.md)、**設計**＝[システム設計](phase2-design.md)。

### 4.1 重要な未解決・後続実装

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-H05 | P1・後続予定 | GameService公開メソッドの独自Connection/TXとWeb共通結果観測の境界 | 06～09の各業務 | 設計9.2のConnection引数付き処理を抽出し、比較・検証・更新・必要なnextBaseSnapshotを同一Connection/TXに集約。独自TXラップ禁止。commit/記録後反映、rollback入力保持、UNKNOWN停止を実業務DBで検証 | R2 D-3/D-10項目2/R-2、R3 B-13/C-13、設計9.2～9.3 |
| P2-H06 | P2・後続予定 | 各業務入口・Mapper／指紋・D04・月別／段階・照会先の具体接続 | 06～09 | サーバー正規化／対象照合、baseSnapshot・実結果ID/ReturnContextをクライアント任せにしない。S01全人物／選択保持、S09/10/13導線、直接POST・異内容再送・12連続保存・全業務障害／停止中非発行を結合検証 | R2 D-10項目3～6/R-4、設計14.4～14.5、テストP2-C01～30/48～54/59～69/73～76 |

### 4.2 未検証・制限・その他の参照先

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、R3 A§3/B-12/C-12/R-7、R4 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | R3 B-12/C-12/R-7、R4 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・後続範囲未検証 | 業務新画面の実ブラウザ、200%/通常画面・モバイル・2PC・性能・実物札／実戦／手計算 | 06～09、10（基盤再確認05-6） | S00はDで実headless36組合せと代表画像目視済み。各業務完成時の実browser・最終版代表結合を確認。画像48枚/同等候補の5条件、実物責任、性能20値/p95/最大も設計どおり記録。HTTP/MockMvcやS00画像で業務画面を代替しない | R1 §8/10、R2 D-8/R-4、R4 D-5/D-7、テスト第2/5章・P2-C31～39/70～72、設計13 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | R1 §3/10、R2 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | R2 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | R2 A-9/E-3/E-8、R4 A-5、AGENTS.md |

R2 D-8の207ID別「当時の確認範囲／後続範囲」とR-4、R3 C-13、R4 A-6はこの表へ統合した残条件の詳細索引として保持する。新たな厳密1対1の自動テスト対応表・全バイト破損／native競合位置の網羅は未作成／未実施（R2 R-4、R3 B-12/C-12）。必要な担当層の証拠対応を05-6・06～10で補い、広いケース群対応だけで全体合格としない。

### 4.3 解決済み・完了した申し送り

| 管理ID | 優先度・状態 | 内容・解決根拠 | 担当工程・確認箇所 |
|---|---|---|---|
| P2-M01 | P3・説明整理済み | SQL冒頭で、新規の未公開DBを内部版0から既存8表の版1に準備するためのファイルと明記 | [05-6成果報告](phase2-step05-6-results.md)、設計14.6、`db/migrations/001_add_game_tables.sql` |
| P2-H04 | P1・解決済み | 初期化再試行・同一DBの管理記録修復・現行版復元先登録。元失敗と保存資料の照合、物理／論理検証、履歴・中断保全・冪等性、通常起動の正式READYを確認 | [STEP05-5成果報告](phase2-step05-5-results.md)。配布先は05-6で再検証し、最終版でSTEP10再確認 |
| P2-H03 | P1・Web統合完了 | 正式READY/Guard・S00・起動中HTTP・メモリ/永続FAILED分離・終了を接続。D49件/全608件・Phase1/Node/実headlessブラウザ/保全が成功 | 05-4-D、R4 D-2/D-5/D-9、設計12.2.1.4 |
| S54D-R01 | P1・解決済み | 固定証明closeの未確認原因が後のclose成功で失われる経路を補修。修正前/後Probeと実別JVMで元原因/不確実性/両ロックをプロセス終了まで保持することを確認 | 05-4-D、R4 D-7/D-5、cleanup-probe-before/fixed.log |
| P2-H02 | P1・内部準備完了 | 正式AuthorityとINITIALIZING/成功/FAILED保存、既存登録、公開後失敗/中断保全を接続。担当49件を含む全559件・Phase1・Node・保全が成功 | 05-4-C、R4 C-2/C-5/C-9、設計12.2.1.3。Web起動接続/正式許可はP2-H03 |
| S54B-R01 | P1・解決済み | 明示承認後、起動後の領域不存在期待をロック用2ディレクトリ＋隣接lockだけの完全一致へ更新。DB/記録/一時DB非作成・作成前状態・未許可/更新拒否・元ロック保持を検証。既存26件を維持し全回帰合格 | 05-4-B、R4 B-10、approval-resolution.md、final4-full-reports/ |
| P2-H01 | P1・判定基盤完了 | 作成前状態と記録、両ロック前後/検証後の再照合と6分類を接続。担当68件を含む全510件成功。正式許可・作成・READYはP2-H02/03 | 05-4-B、設計12.2.1.2、R4 B-2/B-8/B-10 |
| S53-R01 | P1・解決済み | 非SQL例外／重複失敗／close未確認時の原因・接続・必要なOSロックを保持し、追加受付を拒否。元Probe＋追加25件で再現解消、終了後取得を検証 | 05-3-R、R3 R-2/R-3/R-8、ConnectionCleanupRegressionTest |
| S53-R02 | P1・解決済み | CHECK/DEFAULT正規化が引用数値等を同一視する問題を修正。種別・文脈・文字列を保持し、未証明差を拒否。追加15件と元Probeで確認 | 05-3-R、R3 R-2/R-4/R-8、DatabaseVerifierTest |
| S53-R03 | P2・解決済み（分類/表示） | 空パス/不正設定、Lifecycle/DB競合・アクセス等を正式原因とS00へ接続し、誤った案内や保存情報の変更をしない | 05-4-B/D、R4 B-2/B-5/D-2/D-4/D-9 |
| P2-R01 | P2・基盤完了 | R1 §12、R2 A→B/C/Dの所有・期限・NEW/EDIT・token・記録は実装済み。OSロック・固定接続・Lifecycle/終了基盤を維持し、正式起動は05-4-Dで接続済み。実業務接続はP2-H05/06に残す | R2 R-2/R-4、R3 C-13/R-8、R4 D-4/D-9 |
| P2-D01 | P3・文書修正済み | CSRF前段必須→共通入口で所有・token・期限等という順序を明記。実装・保護要件は変更なし | 今回、設計6.1.1/7.2・要件6.4、R2 D-10項目1/R-3 |
| P2-D02 | P3・文書整合済み | A/B/C＝seat1/2/3、回戦番号固定親と実担当者の関係を採用ルールで明確化。version1/8表・起動6分類を再確認。旧版移行の有効仕様はない | 今回、採用ルール§2、Phase1要件P-05/7.1・機能F-09、Phase2要件P2-F08/設計12.2.1。SQL表現残件はP2-M01 |
| P2-D03 | P3・文書修正済み | 古い次工程・全件未実施・Phase2基盤全体未実装という表記を歴史時点と区別。進捗の参照先と共通作業／報告規則を一本化 | 今回、README・AGENTS・Phase2各文書冒頭・Phase1利用ガイドのバックアップ対象表 |

## 5. 最新の検証結果

STEP05-6の対象は基準HEAD `bc9c0f13c26c02c5744f14fd6957223d68240e0e` とSTEP05-6の差分。Windows/JDK21/NTFSでMaven全回帰634件、配布8件、Phase1単独8,004項目、Nodeと固定Chromium・実Chrome／Edgeのヘッドレス表示を確認した。検証用ブランチのCIではWindowsが回帰634件・配布8件、Ubuntu 24.04が回帰475件・配布5件・ループバック専用の配布5件に合格した。両OSのPhase1単独とNodeも成功した。[STEP05-6成果報告](phase2-step05-6-results.md) · [最終CI](https://github.com/inouejuk/hanaawase/actions/runs/48484979376)

Windows実機では2026-12-10 15:45～15:47 JSTの通信切断中に、配布JARの初回起動と終了、第1回戦のCLI保存、同じDBでのアプリ再起動を確認した。Chrome・EdgeともS00がREADYを表示し、ページ要求32件はすべてループバックだった。DBのSHA-256と回戦詳細・再開の結果は再起動前後で一致し、第2回戦・親Bからの再開を確認した。[成果報告の実機検証](phase2-step05-6-results.md#10-windows実機のオフライン検証と完了判定)

STEP05-5の復旧・手動バックアップ・復元とその時点の回帰結果は[STEP05-5成果報告](phase2-step05-5-results.md)を参照する。

## 6. 次工程

**次はSTEP06 プレイヤー管理・試合開始。** STEP05-6の配布・CIとWindows実機のオフライン検証は完了した。

- 復旧コマンドの操作順序と元資料の保全は[利用ガイド](phase1-guide.md#dbの手動バックアップと復元)を参照する。
- 06～09はReadinessGuardと固定ValidatedDatabase、withUpdateDatabase内のCoordinator～同一Connection/TX～操作結果/draft反映を使用する。READYでrecoveryRequired・所有/期限/token・終了未確認を解除しない。旧操作セッション/draft/tokenは再起動で復元しない。
- 安全なS00確認はR4 D-8の専用home/tmpのJava起動例を使う。既存run-web-dev.ps1はhome/DBを通常設定で使うため検証に流用しない。ロックファイル削除や実利用DBによる試験を行わない。
