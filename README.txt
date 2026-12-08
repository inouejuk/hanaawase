花札得点計算アプリ 開発状況と資料案内

2026-12-08 STEP05-3 作業C：DB初回準備・実Web Lifecycle接続
  作業A/Bのパス・両OSロック・既存DB全検証へ初回準備基盤を接続しました。
  本番Webは正式な作成・利用許可が未実装のため、DBを自動作成せず更新503を維持します。
  正常既存DBの検証成功も、通常利用の許可を意味しません。STEP05-4には着手していません。
  Web起動はuser.home直下のLifecycleロック、既存親のDB隣ロックを作成・保持する場合があります。
  検証起動では実施記録の専用home/tmp/DBを使用し、実利用homeや実データDBを指定しないでください。
  一時DBの非置換公開はWindows既定JDK21 provider＋NTFSの同一ディレクトリに限定します。
  Linux等の公開は未対応として拒否します。新規依存ライブラリは追加していません。
  実施結果・終了契約・専用環境での手順：phase2-step05-3-results.md 作業C。
  以下の過去工程の「未実装」表記は当時の記録です。現在の利用範囲はこの追記を参照してください。

2026-12-08 STEP05-3 作業B：既存DB検証・安全な接続基盤
  実施結果：phase2-step05-3-results.mdの作業B。8テーブルの構造・制約・固定48枚・物理/参照/保存データの整合性を検証します。
  検証証明は固定DBと元の両OSロックに結び付き、正式READYとは区別します。
  WAL形式や非空journal等は検証不能として保全・停止し、自動修復や別DB切替えを行いません。
  本番Webは引き続きDB未準備・更新503。作業Cの初回準備・Lifecycle接続は未実装です。
  以下の作業Aの記載は当時の記録として保持します。

2026-12-08 STEP05-3 作業A：共通DBパス・OSファイルロック
  実施結果：phase2-step05-3-results.md。CLI全更新はJava側でDB別ロックを取得します。
  ハードリンクDBはサポート対象外、リンク数1を確認できない場合も停止します。
  WindowsではOS標準fsutil、Linuxではunix:nlinkを使用します（Linux実行は今回未確認）。
  ロックファイルを削除して競合を回避せず、対象アプリ等の終了後に再実行してください。
  稼働中の外部ツールによるDB・親・ロックのリンク作成／移動／置換はサポート対象外です。
  本番Webは引き続きDB未準備・更新503。作業B/CのDB検証・準備・Lifecycle接続は未実装です。

開発環境・回帰テスト（2026-12-07 環境整理）
  必須：JDK 21、Maven 3.6.3以上。今回確認したMavenは3.10.1です。
  PowerShellスクリプトの実行にはWindows PowerShellまたはPowerShellが必要です。
  Node検証を行う場合は別途Node.js 22.13以降が必要です。
  コマンドはプロジェクトルートで実行します。cleanの前に起動中のアプリをCtrl+Cで終了してください。

  標準Mavenが利用できる環境：
    mvn --batch-mode --no-transfer-progress '-Dmaven.repo.local=build/ci-m2' clean verify
  このPCのローカルMavenを使う場合（PATH変更不要）：
    & .\.mvn\wrapper\bin\mvn.cmd --batch-mode --no-transfer-progress '-Dmaven.repo.local=build/ci-m2' clean verify
  取得済み依存だけで動かす場合は -o を追加できます。初回取得にはネットワークが必要です。
  build/ci-m2は依存キャッシュで、cleanによるtargetの削除後も保持されます。

  Maven本体は .mvn/wrapper に配置していますが、正式なMaven Wrapperではありません。
  mvnw.cmd等の正式導入はSTEP05-6で検討します。今回は追加していません。
  Maven本体・依存キャッシュ・Node実行ファイル・ビルド生成物はGit管理対象外です。
  新規クローンにはこれらが含まれないため、標準JDK/Maven等を用意し依存を取得してください。
  過去の実施記録にあるユーザー配下のMaven絶対パスは、当時の配置を表します。

  既存のPhase1検証：
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
  開発用CLI例（必ず専用の未使用DBパスを指定）：
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Development -Database .\build\cli-demo-new.db -Action init
  開発用Web起動（ビルド後）：
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run-web-dev.ps1
  URL：http://127.0.0.1:8080/startup。停止は起動したターミナルでCtrl+Cを押します。
  現段階ではS00のDB未準備表示が正常で、Webの試合操作はまだ利用できません。

  開発用一時領域：build/tmp/junit、build/tmp/phase1、build/tmp/cli、build/tmp/web。
  開発用Webログ：build/logs/development-server.log。
  テスト用user.homeはbuild/phase2-verification内に隔離します。
  通常のCLI（-Developmentなし）や java -jar .\target\hanaawase-1.0.0.jar の実行設定は維持しています。
  Windows全体のPATH/TEMP/TMPは変更しません。Surefire起動用等のOS一時ファイルは標準領域を許容します。

2026-12-07 STEP05-2 作業A～D実施記録：phase2-step05-2-results.md
Phase1接続・回帰、共通更新制御、単一所有・期限、NEW/EDIT・フォーム・トークン、DB結果管理を基盤範囲で実装・検証しました。
OperationStoreは実行中1件・直近終了1件。結果不明・commit後の反映失敗では全更新を停止します。
手動照会 /operations/{照会ID}/status は読取り専用です。Webは引き続きDB未準備・業務更新不可です。
STEP05-2の基盤完了と、76受け入れ条件・207ケースの全体合格は区別します。STEP05-3には着手していません。
人工配分のPhase1回帰と、月別0・2・4枚を満たす計算fixtureを区別して記録しています。

2026-12-07 STEP05-1実施記録：phase2-step05-1-results.md
Spring Boot 4.0.10・S00表示・CSRF・HTTPセッション・共通エラーの基盤を追加しました。
Webは127.0.0.1:8080/startupでDB未準備を表示し、DBの準備・接続・業務更新は行いません。
起動・停止手順、検証結果、未実施項目は上記記録を参照してください。次工程はSTEP05-2です。
以下のSTEP04までの記述は過去の工程記録として保持します。
確認日：2026-11-30（日本時間）
Phase2設計案内更新日：2026-12-03（対応DBをuser_version=1・8テーブルに統一）
STEP04案内更新日：2026-12-07（受け入れ76条件を設計ケース207件へ展開。全件未実施）

DB物理設計・現行8テーブルの準備・DB制約検証まで完了しています。
承認済みのプレイヤー管理・得点枠・代打・固定表示名を現行資料に統合しました。
Phase1（STEP 1～5）のコンソール版は実装・検証済みです。Phase2の手入力画面とPhase3の写真認識は未実装です。
使い始める場合は phase1-guide.md を参照してください。Phase2までのMVPは未完成です。
DBの手動バックアップ・復元は phase1-guide.md の「DBの手動バックアップと復元」を参照してください。
停止・DB一式の保全・SQLite検証・別パスへの復元と、現在のPhase1／未実装のPhase2の違いを記載しています。
GitHubへのソースコードのプッシュはDBのバックアップにはなりません。

資料の読み方
  1. # 花札得点計算アプリ：開発方針と採用ルール.txt
     Java・SQLite、開発順序、3人48枚、16役・4例外・得点式の基準。
  2. phase1-requirements.md
     Phase1の要件・入力と出力・採用ルール・受け入れ条件。
  3. phase1-functional-spec.md
     F-01～F-18の機能仕様。試合、計算、保存、プレイヤー管理、個人成績、代打。
  4. db/DB設計.md
     8テーブルの論理・物理設計、PK/FK、ER図、新規初期化・検証方法とバックアップ復元時の保護。
  5. phase2-requirements.md
     Phase2 STEP01の要件定義案。プレイヤー一覧と通算平均、A・B入力とCの補集合、画面遷移、同月枚数の入力検証。
  6. phase2-screen-design.md
     Phase2 STEP02の画面設計・画面遷移設計。主要8画面・補助5画面、スマートフォンの配置、入力状態、保存・戻り先を定義。
  7. phase2-design.md
     Phase2 STEP03のシステム設計。共通更新制御・起動・DB保全と工程別の検証範囲。
  8. phase2-test-cases.md
     Phase2 STEP04のテスト設計。全76条件に対する207設計ケース、前提・手順・期待結果・工程・実施記録形式。
  実装時はプロジェクト直下の要件定義書・機能仕様書と、db配下のDB設計書を参照してください。

DBファイルと検証
  ・対応スキーマはuser_version=1・既存8テーブルのみです。現行版以外は変換せず停止します。
    新規DBは全構成と札マスタの検証後に利用し、アプリ更新で既存DBを再初期化しません。
  ・db/hanafuda_cards.db：現行SQLite。8テーブル・38カラム、user_version=1。
    cardsは6カラム・48件、札点264。残る7テーブルは空です。
  ・hanafuda_cards.sql / hanafuda_cards.csv：現行の札マスタ。
    初期化SQLは空のDB用です。既存DBには再実行しません。
  ・db/migrations/001_add_game_tables.sql：新規DB準備に必要な7テーブル・索引・版設定のDDL。
    札マスタSQLと組み合わせて新規DBをversion 1にします。既存DBへ適用しません。
  ・db/verify-schema.mjs：開発用の12項目のDB制約テスト。
    2026-11-30に再実行し12項目すべて成功しました。
    実行方法：Node.js 22.13以降で node db/verify-schema.mjs
    実DBは読み取り専用で確認し、試験データはメモリ上だけに作成します。

現行の設計判断
  ・全試合共通のplayer_idと、試合内のseat_no=1～3を区別します。
  ・代打は回戦間のみ。同じ枠に復帰でき、個人平均は本人が担当した確定回戦だけで計算します。
  ・マスタ名は変更可。試合参加登録時の名前は固定し、過去表示名を保持します。
  ・players.is_activeで候補を制御し、無効化で履歴は消しません。
  ・rounds.statusは設けず、行の存在で確定済みを表します。
  ・3結果・48枚・個人別得点式・試合状態更新は、Javaの同一トランザクションで保証します。

STEP 2の成果物（2026-11-30）
  ・札マスタ48件・264点、CSV・初期化SQL・既存SQLiteの全6列一致を確認しました。
  ・samples/README.md：利用方法。samples/manifest.json：データ一覧。
  ・正常回戦4例、不正入力12例、役判定41例と固定期待値を準備しました。
  ・test-cases.md：期待得点の手計算と検証観点。
  ・node samples/verify-data.mjs でデータの整合性を確認できます。
  ・実DBへのサンプル登録は行っていません。STEP 2時点ではJavaアプリのテストは未実施でした。

STEP 3の成果物（2026-11-30）
  ・scoring-design.md：クラス設計・Javaからの呼出例・ビルドと検証方法。
  ・src/main/java：札点、16役、4例外、回戦得点と入力検証をJava 21で実装。
  ・画面・DB・外部ライブラリを使用しません。CSVの札マスタとメモリ上の入力で計算します。
  ・build.ps1 -Verify：役41例、正常回戦4例、不正回戦8例、追加9項目のJava検証が成功。
  ・STEP 3時点ではJSON解析は未実装でした。STEP 5でアプリのJSON入力を実装済みです。

STEP 4の成果物（2026-11-30）
  ・step4-test-results.md：確認範囲、テスト件数、期待値、実行結果。
  ・build.ps1 -Verify で既存62件と追加7,778件、合計7,840件のテストがすべて成功。
  ・役の重複例外、短冊の全組合せ、48枚の不足・重複・過剰、1,000通りの配分で得点合計0を確認。
  ・個人別の期待得点、札順・人物順の変更、カス札1枚の移動による得点変化も確認。
  ・計算ロジックの修正は不要でした。画面・DBを使わず確認しています。

STEP 5の成果物（2026-11-30）
  ・phase1-guide.md：コンソールの使い方・設計。step5-test-results.md：結合テスト結果。
  ・回戦得点・全取り札・成立役をSQLiteに保存。累計と競技順位は保存済み回戦から算出します。
  ・3/6/9/12回戦、自動終了、修正・削除・再開、固定名・代打・個人平均・役履歴に対応。
  ・JSONの型・必須項目・構文・重複キーを検証。Main.java、run.ps1、依存関係設定を追加。
  ・既存7,840件と結合92件、計7,932件が成功。実DBにはテストデータを追加していません。
  ・検証はJava検証クラスで実行します。JUnitは未導入です。

次の作業
  1. Phase2 STEP01～03に続き、STEP04のphase2-test-cases.mdを作成。P2-T01～76の76受け入れ条件を207設計ケースへ展開した。行内の境界値・組合せを展開した実行件数は別に数える。全ケース未実施。
     次はSTEP05-1のSpring Boot導入・ブラウザ表示へ進む。fixture実体・自動テストは各担当工程で作成し、実機OS製品名・PC情報等の未取得情報を実施前に記録する。
     STEP05-1～05-6で基盤を整備・検証し、STEP06～09で各機能を共通更新制御へ接続する。STEP05は6工程の総称とする。STEP05-6は基盤のJAR化・オフライン・CI検証、STEP10は全機能の最終版で同検証と実機・実戦テストを再実施する。
     工程表はphase2-screen-design.mdの第1章、作業・検証・引継ぎ条件と全76項目の工程対応はphase2-design.mdの第14.3～14.5章を参照。STEP04ではテスト設計文書と資料案内を更新し、アプリ実装・テスト実行・実データDB更新は行っていない。
  2. Phase3で写真認識による入力を追加する。
  画像本体の存在・品質・配置との対応はPhase2以降に確認します。
