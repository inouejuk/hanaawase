花札得点計算アプリ 資料・開発環境案内

現在の到達工程・次工程・実装済み範囲・検証結果・申し送りは
  phase2-current-status.md
を参照してください。進捗は同ファイルで上書き管理します。
仕様の正本は承認済みの採用ルール・要件・設計です。
各工程の成果報告書は当時の履歴と証拠であり、過去の「未実装」「次の作業」を現在の状態として読み替えないでください。

資料の読み方
  ・AGENTS.md：配置・参照・工程範囲・共通実装／検証・報告のルール。
  ・# 花札得点計算アプリ：開発方針と採用ルール.txt：採用ルールと承認済み工程表。
  ・phase1-requirements.md / phase1-functional-spec.md / scoring-design.md：計算・保存・CLIの要件と設計。
  ・phase1-guide.md：CLIの使い方、協調ロック・外部SQLiteツールの制限、手動バックアップと別パス復元。
  ・db/DB設計.md：現行8テーブル、PK/FK/制約、札マスタ、新規初期化と保全。
  ・phase2-requirements.md / phase2-screen-design.md / phase2-design.md：要件・画面・システム設計。
  ・phase2-test-cases.md：76受け入れ条件と207設計ケース、担当層・環境・証拠形式。
  ・phase2-step05-1-results.md ～ phase2-step05-6-results.md、phase2-step06-results.md、phase2-step07-a-results.md：工程別の実施履歴。
    必要な箇所と最新の解決判定へ、phase2-current-status.mdから辿ってください。
  ・samples/README.md / test-cases.md / step4-test-results.md / step5-test-results.md：Phase1のfixture・検証履歴。

開発環境とコマンド
  ビルドにはJDK 21が必要です。Maven Wrapper 3.3.4はMaven 3.9.11を取得し、SHA-256を照合します。
  PowerShellスクリプトにはWindows PowerShellまたはPowerShellが必要です。
  Node検証にはNode.js 22.13以降が必要です。確認済みの実版・OS/FSの対応範囲は最新状態を参照してください。
  コマンドはプロジェクトルートで実行します。MavenとPhase1検証を同時実行せず、cleanの前に起動中のアプリをCtrl+Cで終了してください。

  既存キャッシュを使う共通検証（オフライン）
    Windows  powershell.exe -NoProfile -File .\scripts\verify.ps1 Check
    Ubuntu   pwsh -NoProfile -File ./scripts/verify.ps1 Check
  末尾を All にすると、OS別の回帰・配布JAR・ブラウザ・Phase1単独・Nodeを順に検証します。
  変更中の個別検証は Focus -Tests CardSelectionTest 等を使います。準備と全モードはci-setup.mdを参照してください。
  実行ログと検証対象のハッシュはbuild/phase2-verification/runs/の実行別フォルダに残ります。
  Wrapper本体と依存関係の初回取得にはネットワークが必要です。取得済みなら -o を指定できます。
  配布検証用の -Pdistribution、固定Chromiumの準備、CIの実行内容はci-setup.mdを参照してください。
  Maven本体・依存キャッシュ・Node実行ファイル・build/とtarget/はGit管理対象外です。

  Phase1単独検証：
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
  開発用CLI例（必ず専用の未使用DBパス）：
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Development -Database .\build\cli-demo-new.db -Action init
  開発用Web起動（ビルド後）：
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run-web-dev.ps1
  URL：http://127.0.0.1:8080/startup。停止は起動したターミナルでCtrl+C。ブラウザを閉じるだけでは停止しません。
  run-web-dev.ps1はtmp・Tomcat・ログを開発用へ置きますが、user.homeとDBは通常設定を使います。
  検証には実利用home/DBを使わず、phase2-step05-4-results.mdのD-8にある専用homeでの起動手順を使用してください。
  Webの現在の許可状態は最新状態ファイルを確認してください。S00表示成功だけで正式READYや業務利用許可とは判断しません。

  Node検証は node scripts/verify-node.mjs を実行します。
  build/tmp/に作る専用DBを両検証スクリプトに渡します。
  Maven cleanで失われる必要なSurefire結果等はbuild/phase2-verification/配下の専用証拠領域へ保存してください。
  Windowsでテスト用の新規ファイルまで作成拒否になる場合は、同じ実行環境でbuild/とtarget/を比較してください。
  実行アカウント、制限付きトークン、親からのアクセス権の継承を確認します。STEP07-Aの調査記録はphase2-step07-a-results.md第7節を参照してください。
  異常系テストの意図的な拒否は維持し、権限の一括リセットやテスト出力先の実利用領域への切替は行いません。

配置とデータ保全
  ・配布先ではJDK 21とtarget/hanaawase-1.0.0.jarを用意し、 java -jar <JARのパス> で起動します。
    ブラウザで http://127.0.0.1:8080/startup を開き、S00の利用準備を確認します。
    READYで「プレイヤー一覧・試合開始へ」を開き、「操作を開始する」を押します。人物を登録し、A・B・Cの順に異なる3人と予定回戦数を選び、確認画面で開始します。第1回戦の担当者と親を表示します。
    A、Bの順に取り札を選びます。各月0・2・4枚にそろえて進むと、残りがCの取り札になります。
    実物のCの札と一致したら3人の取り札を確認します。違う場合はAかBを訂正してください。
    Aを変更すると、確認後にBから重複した札だけを外します。取消なら編集中のAが残ります。Bの各月を0・2・4枚にそろえ、Cと3人の札を再確認してください。
    3人の取り札を確認し「この内容で確定して計算」を押すと、第1回戦を保存し、回戦得点・成立役の内訳と次の親枠を表示します。
    未保存の入力は操作終了・30分の無操作による失効・アプリ終了で失われます。保存済みの結果は再起動後も確認できます。
    表示だけの失敗は結果画面を再読込します。試合番号1の第1回戦なら http://127.0.0.1:8080/games/1/rounds/1 を開きます。
    応答が途切れたら再送せず、確認画面の「保存状況を確認」または開始画面の直近の保存状況を開きます。更新停止時は画面の復旧手順に従います。
    回戦結果で「累計得点を見る」を選ぶと、枠別の順位と回戦別の得点が表示されます。「履歴を見る」で交代と各回戦時点の累計を確認し、回戦番号から詳細を開けます。
    全予定回戦が確定した試合では「最終結果を表示」で優勝した全枠を確認できます。試合番号1の履歴は http://127.0.0.1:8080/games/1/history です。
    累計得点の「次回戦へ」で、まだ保存していない最小番号の回戦に進みます。担当者確認が表示されたら、3枠の担当者を確認して「この3人で入力へ」を押します。
    再起動後は「操作を開始する」→「保存した試合を再開」→「この試合を再開」と進みます。終了した試合は履歴と最終結果を確認できます。
    Aの入力画面で「再開」を選ぶと、試合一覧に移動できます。別の試合に切り替えると今の未保存入力が失われるため、切替前に確認してください。
    Aの入力画面で「代打」を押し、対象枠と交代候補を選びます。現在の担当者と交代後の担当者、解除される札を確認し「この担当者で次回戦へ」を押します。
    同じ枠の有効な所属者へ復帰できます。「変更なし」なら札と確認は残ります。交代後は担当者を確認し、Cと3人の取り札を再確認してください。
    代打の所属はすぐに登録され、出場は回戦の確定時に記録されます。再起動後は未保存の交代予定が失われるため、再開時に担当者を確認してください。
    保存済み回戦は、Aの入力画面で「修正」から回戦を選ぶか、試合履歴の「回戦詳細・修正・削除」で回戦を選び「この回戦を修正」を押します。
    その回戦を担当した3人を確認し、A・Bの札を訂正してCと全員の札を確認します。「第○回戦を更新する」で得点と役を再計算し、修正元に戻ります。
    「修正を取り消す」では修正中の内容だけを破棄します。次回戦の入力を引き続き使える場合、その担当者と札は修正保存後も残ります。
    削除する場合は、試合履歴で回戦を選び「この回戦を削除」を押します。試合番号、回戦番号、得点と担当者を確認してください。削除後は復元できません。
    入力中の回戦を続けられない場合は、入力の破棄を別途確認します。取消時や削除に失敗したときは入力が残ります。
    後続回戦の番号は変わりません。再開時には、最も小さい未登録番号と3人の担当者を確認します。終了した試合も、未登録の回戦ができると進行中に戻ります。
    削除の応答が途切れた場合は再送せず、開始画面の「直近の回戦削除の操作状況を確認」から履歴を開いてください。
    個人成績の詳細はWeb版では準備中です。
    JARにはSQL、札マスタ、48枚の札画像、静的資源と実行時ライブラリを同梱します。
    札画像の出典とライセンスはS00のフッターから確認できます。専用復旧コマンドはphase1-guide.mdを参照してください。
  ・開発用一時領域：build/tmp/junit、build/tmp/phase1、build/tmp/cli、build/tmp/web。
    開発用Webログ：build/logs/development-server.log。テスト用user.homeはbuild/phase2-verification内に隔離します。
  ・通常CLI（-Developmentなし）と java -jar .\target\hanaawase-1.0.0.jar は通常の実行設定を使います。
    検証には実利用home・実DBを指定しません。PC全体のPATH/TEMP/TMP等は変更しません。
  ・対応DBはuser_version=1・既存8テーブル。非対応版は変換せず保全・停止します。
    DBの新規公開と管理記録保存にはOS/FSの対応制限があるため、最新状態と設計12章を確認してください。
  ・hanafuda_cards.sql / hanafuda_cards.csvとdb/migrations/001_add_game_tables.sqlは新規DB準備用です。
    途中の内部版0や歴史的なファイル名を既存版0 DBへの移行許可と解釈せず、既存DBへ再適用しません。
  ・実データdb/hanafuda_cards.db・実利用管理記録・既存バックアップを検証で変更しません。
    ロックファイルを削除して競合を回避しません。外部SQLiteツールによる直接更新は本アプリの協調排他を迂回できます。
  ・手動バックアップは全接続停止と保全・検証を伴うphase1-guide.mdの手順に従います。
    GitHubへのソースコードのpushはDBのバックアップにはなりません。

開発工程と最終判定
  承認済みの工程分割・依存順・完了条件はphase2-design.md第14.3～14.5章を参照してください。
  STEP05-4はA→B→C→D、STEP05-6は基盤の配布・オフライン・CI、STEP10は完成した全機能の最終検証です。
  現在の進捗はphase2-current-status.mdだけで管理し、基盤回帰成功をMVP完成や全条件合格に置き換えません。
  将来のPhase3で写真認識入力を追加する方針を維持します。
