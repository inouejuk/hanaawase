# Phase2 STEP07-A 成果報告

2026-12-13（日本時間）／基準 `main 812d6fd9fca82bdf59007a1b8c3292ef90c91754` ＋ローカル作業差分

## 1. 目的・範囲

[STEP06](phase2-step06-results.md) の試合開始と第1回戦NEWを引き継ぎ、S02のA、S03のBの入力・検証とCの算出までを接続した。S04は残り枚数とIDの表示に限定した。[システム設計14.4](phase2-design.md) の工程順と進捗を07-A・B・Cに分けた。要件、受け入れ条件、画面仕様、採用ルールに変更なし。

## 2. 実装概要

| 層 | 入力と反映 |
|---|---|
| 画面 | 試合・予定数・回戦・3人の所属名・固定親・未保存を表示。S02通常の4機能は位置と無効理由を表示。EDITは修正中と取消の未実装を表示。各月4列で画像・月・名前・IDを固定し、ラベル全体とチェックボックスで選択・解除。BではAの位置に「Aの札」を残して無効化する。 |
| 編集・保留 | 送信前はブラウザ内だけで枚数・奇数月・訂正案内を更新。A/Bそれぞれの保留は `pendingACardIds` / `pendingBCardIds`。nullは保留なし、空配列は明示した0枚。フォームの先頭の `cardIds=present` で入力欠落と区別する。戻る操作やJavaが受け取った奇数月の選択は反映済み札と別に保持する。 |
| 検証・算出 | 集合化前に整数表記・マスタ存在・同一人重複・B入力時のAとの重複を検証。各月0・2・4枚で進行。`NEW → A_VALID → B_VALID` の順に反映し、Cは検証済み48IDの差集合から毎回導出する。Cの受付・永続化や確認済みへの遷移はない。保留中は依存する画面へ進ませない。 |
| 画像 | DBのcardsから既存CardMasterを取得。Javaは同梱PNGをパスごとに初回デコードし、欠落・破損は札を示してGET・POSTとも停止。ブラウザも未読込・失敗時は進行を止め、再取得する。実物で同月・同一絵柄で目視区別不能・同種・同点・全16役同一の場合に限り未割当IDを選べる。現行画像は該当0組の判断を維持。ID変換や候補の自動割当はない。 |

`GET /drafts/{id}/{a|b|c}` はReadinessGuardと所有者向けの公開状態を使い、入力・revision・期限を更新しない。`POST /drafts/{id}/selection` はCSRF検証、ReadinessGuard、RoundDraftServiceの `UPDATE_INPUT` とUpdateCoordinatorの共通受付を通す。既存OperationSession・OperationStore・draft管理を再利用し、所有・期限・処理中・復旧要否・起動ID・世代・revision・ID・対象試合／回戦・入力段階・担当確認を検査する。設計9.1のメモリ内更新にDB更新用の操作トークンは発行しない。余分なトークンやCの指定は拒否し、旧未受付トークンは共通制御で失効する。

固定ValidatedDatabaseの同一接続・読取TXで試合、3人の枠別所属、札マスタを取得する。接続終了後、取得したマスタで検証し、受付済みの更新だけをdraftへ反映する。DB書込み、保存時の競合判定・COMMIT結果記録・nextBaseSnapshot取得は今回の札入力には発生しない。既存baseSnapshotを維持した。

## 3. 変更ファイル

- 新規Javaは `web/application/{CardSelection,CardInputService}.java`、`web/controller/CardInputController.java`。既存の `InputModels`、`DraftStore`、`UpdateRejectedException`、`GameSetupController`、`SecurityConfig` を更新。`persistence/GameService.java` の既存接続を受ける試合読取を公開した。
- `src/main/resources` の `templates/{first-round,error,startup}.html`、`static/css/common.css` を更新し、`static/card-input.js` を追加した。
- `CardSelectionTest`、`CardInputServiceTest` を追加。`DistributionBrowserIT`、`DistributionResourcesIT`、`.github/workflows/ci.yml`（Ubuntu対象に純粋な札検証を追加）を更新した。
- `README.txt`、`phase1-guide.md`、`phase2-design.md`、`phase2-current-status.md`、本書。削除ファイル、新規依存、DB定義・マスタ・Phase1の計算／CLI入力契約の変更なし。

## 4. 受け入れ条件・ケース対応

以下は[テストケース](phase2-test-cases.md)のうち07-Aで実行可能な部分。複数工程にまたがる条件の全体合格は保留する。

| 対応 | 今回の確認 |
|---|---|
| P2-T09～11／C09～11 | 各月の16部分集合をA・Bで384通り。0・全6通りの2・4枚は許可、1・3枚は選択維持と進行拒否。1月1枚＋2月1枚も拒否。訂正と月へのフォーカス移動。 |
| P2-T12～15／C12-01・13-01・14-01・15-03の入力部分 | A札の無効表示と直接POSTの重複拒否。重複・未知・小数・空・非整数・入力欠落を検出。Q、SPLIT、ALL-A/B/Cの補集合。戻る、順序差、保留Bと反映済みBの維持、A変更の保留。 |
| P2-T24・70～72／C24-01～05・71・72の入力部分 | CSV・DB・JAR・DOMの48ID、PNGと出典一覧のハッシュ、月・名前・配置。欠落／破損した試験用JAR、ブラウザだけの画像遮断と再取得をNEW・EDITで検証。5条件の案内を確認。 |
| P2-T25・31・32／C25・31・32の該当部分 | 親枠・担当者、通常と修正の区別、確認未了・枠違いの拒否。マウス・Tab・Space・ボタンのEnter、チェックと文字、44pxの操作領域、長い名前・拡大時の表示。 |
| 共通制御、P2-H05／H06の入力部分 | STEP06からの接続、CSRF欠落、別セッションの有効CSRF、直接GET／POST、旧revision・世代・起動ID、期限直前GET・失効、未受付トークン失効、余分な入力を検証。専用DBでBUSY、非READY、ROLLED_BACK後の保留B維持、UNKNOWNとCOMMIT後反映失敗による更新停止も確認。 |

EDITはテスト専用に既存のdraft生成処理で作成し、実際のSpringアプリで操作した。保存済み回戦からの正式開始はSTEP09の対象。

## 5. 最終検証・証拠保存先

実施はWindows、JDK 21.0.13.1+2、Maven 3.9.11（オフライン）、Node 22.22.0。証拠は `build/phase2-verification/step07-a/` 配下、配布物は `target/hanaawase-1.0.0.jar`。時刻は12月13日（JST）。

| 実施時刻 | 検証・結果 | 証拠 |
|---|---|---|
| 00:04～00:24 | `-Pdistribution clean verify`。Surefire 33スイート668件合格（新規16＋5件を含む）。Failsafe 9件中8件合格、1件は案内文のテスト指定で停止。 | `verify-20261213-000455/` のmaven.log、source.sha256、各reports。先行試行は `focus.log` と `prior/` |
| 00:25～00:27、00:34～00:36 | テスト指定を直したDistributionBrowserITだけを再実行。通常サンドボックスでは終了待ちで失敗、Windowsユーザー環境で2件合格。既存の合格XMLと合わせ `scripts/verify-ci-reports.ps1` の通常・配布両方で **668件・9件、失敗／エラー／スキップ各0**。 | `recheck-20261213-002500/`、最終 `recheck-20261213-003422/` の `{surefire,failsafe}-summary.log`、maven.log、source.sha256、配布レポート |
| 00:08～00:09 | Chrome 158.0.8127.109でALL-A、Edge 158.0.4370.61でALL-B。専用プロファイルで各S02・S03の768×800、1024×768、1280×800、1920×1080、1920で200%を確認。255文字名を含め横はみ出しなし。 | `VerifyDisplay.java`、`display-20261213-000803/` のversions.log、display.log、画面20枚 |
| 00:20 | 既存の試合作成系を使う障害注入と札入力の更新停止・保持を追加確認。Nodeの札・fixture、スキーマ12項目と両画面JSの構文検査に合格。 | `VerifyControl.java`、`control-20261213-002035/control.log`、`node.log` |
| 00:36～00:41 | Phase1単独で62＋7,778＋164＝8,004件合格。`build.ps1 -Verify` の出力採取中にPowerShellの標準エラー出力の統合とStop設定でSLF4Jの既知警告が停止扱いになったため、同じコンパイル結果・引数・隔離環境で最後のPersistenceVerificationだけを標準出力と標準エラーを分けて完走した。 | `phase1.log`、`phase1-persistence.log` |

Playwright 1.58.0／Chromium 145.0.7632.6で配布JARのNEW、テスト起点のEDITを確認。配布ブラウザからの外部要求0件。全回帰と再検証の間のソース差分は `DistributionBrowserIT.java` のテスト指定だけで、JARのSHA-256は `a7f5ab4f277adf777d036e5da58a4bfd7924591f72591878bc12727d5ea0e307` で一致した。変更対象19ファイルと合格済み配布テストのXMLの照合は `source-check.log` に記録した。最終の合計は同一ケースを二重計上していない。

## 6. 実利用データ保全

テストは既存の `build/tmp/`、`build/phase2-verification/`、`build/step5-*/` 等の専用DB・home・tmpと配布試験の専用作業領域で実施。テストDBは試合開始直後と取り札入力後の全バイトが一致した。実利用DB  `db/hanafuda_cards.db` は開始前後でSHA-256が `A497877B00C58E4A78D6398A24825C990B503C68A7EDD936DFCB618E95C797AE` のまま、付随ファイルの増加なし。実homeの `.hanaawase` は開始前後とも存在せず、実利用バックアップは操作していない。証拠は `before.log` と `after.log`。

## 7. 書き込み拒否の原因・解消と残る制約

### 出力領域の調査

- 最初に `C:\project\hanaawase\build\phase2-verification\step07-a` と `maven-home` の作成、続いて同じ配下の `control-20261213-001059` 作成で拒否。親が未作成の間は `before.log` も出力できなかった。JUnitの一時領域を使うMockito初期化でもIOExceptionが発生した。
- 同じ通常サンドボックスで、未使用の一意名を使った作成が `build`、`build/tmp`、`build/tmp/junit`、`build/phase2-verification`、その直下の `step07-a` の全てで `0x80070005`。対照の `target` は成功した。Maven・テストを起動しないWindowsの直接操作で再現し、同じパス・設定のまま解消した。既存ファイルのロックやパス、環境変数、テスト設定に原因を示す結果はない。
- 実行主体は `whoami` で確認した CodexSandboxOffline。通常のグループには変更権限があった。Windowsは[制限付きトークン](https://learn.microsoft.com/en-us/windows/win32/secauthz/restricted-tokens)に対して制限用SIDでもアクセスを検査する。プロジェクト直下と `target` のアクセス許可10件に対し、既存の `build` では継承有効でも7件のみ。現トークンの制限用SID（末尾4024677041）に合う変更許可が継承されていなかった。これが直接原因。異なる所有者の一部ではACL変更も拒否されることを確認した。いつ継承差が生じたかは特定していない。

### 修正と再発条件

- プロジェクト内の生成領域で所有者ごとに既存の[継承設定を再適用](https://learn.microsoft.com/en-us/windows/win32/secauthz/automatic-propagation-of-inheritable-aces)。`build` で既存DACLを維持して親からの継承を再評価し、Windowsが継承可能な子にも伝播した。所有者が異なる等で残った項目は個別に確認し、一般ユーザー所有11件、サンドボックス所有6件に限定して継承を再適用した。対象は検証出力、tmp、Phase1コンパイル出力・fixtureなど。`build/tools`、`build/ci-m2` の既存ACLは変更前後で一致。再解析ポイント、継承保護や明示拒否を直接変更せず、明示許可の追加・一括リセット・所有権変更は行っていない。
- 管理者権限、プロジェクト外やOS全体の設定変更、サンドボックスの緩和、異常系の拒否解除、出力先の変更は不要だった。調査前に別の実行権限で開始済みの全回帰と、修正後の通常サンドボックスの検証を区別した。
- 修正後は通常サンドボックスで元の拒否パス、既存出力先39か所で作成・書込・読取・検証用一時物の削除、JVMの `build/tmp/junit` への作成、Mockito初期化が成功。追加の制御試験も同じ出力先で再開できた。証拠は `access/{token,before-acl,after-acl,before-probe,after-probe,outputs,java-temp}.log`。初期診断は `target/step07a-access-diagnosis` を使用。
- 現在の継承で新規出力にも適用される。別の制限用SIDへの切替、異なる所有者が作った古い出力の再利用等で再発し得る。実行主体、未使用名での作成、親と出力先の継承差を比較し、意図したテスト用拒否と分ける。ビルドから権限を自動変更する処理は追加していない。

### テスト中の修正と制約

- 初回の空集合に対するAssertJの比較を、対象IDと一致する要素が一つもないことの検査に直した。期限の結合試験には時刻を進められる固定Clockを使用。Mockitoの初期化は上記のとおり独立に再確認した。
- 試行時、Playwrightが無効な札のラベルへの通常クリックを待ち続けた。無効の検査と画像中央への実マウス操作を分け、チェックが入らず0枚のままを検証した。全回帰では有効期限と同等札の案内が同一CSSクラスのため、テストが一意に特定できなかった。各案内を別々に特定して両方の文言を検証した。
- 通常サンドボックスの再検証では札入力と画面遷移の後、`windows-console.ps1` の子JVMのCtrl+C応答が20秒以内に得られなかった。ファイル出力は正常。終了判定・制限時間は維持し、許可された通常Windowsユーザー環境で同じJARとテストクラスを再検証した。コンソール通知の環境差の詳細は未確定で、サンドボックス内の終了試験は再発の可能性がある。
- JavaScript無効時は設計11.2に従い、手動の画像確認案内、フォーム送信とJava検証を残した。ブラウザ側だけの読込失敗の自動検知はJavaScript有効時に検証。実物札の同等性、全画面での性能20回測定、実戦、他PC・モバイル、固定候補版の全条件、リモートCIは未実施。後続の検証は[最新状態](phase2-current-status.md)のP2-V03～05に従う。

## 8. 次工程への申し送り

- 07-BでS04のC確認、S05全体確認と訂正を実装する。現時点でBの保留や検証済みB（0枚を含む）があるとき、Aの実質変更は保留にとどめる。反映済みと同じ集合へ戻すと続行できる。D04承認・取消、Aの反映と重複分のみの解除、B再検証とC再算出を一体で扱い、非重複札を維持する。
- 反映済み配分と段階が変わらない場合、既存の確認を更新後のrevisionに引き継ぐ。確認・保存可否は両方の保留がnull、現draft・revision・段階・担当確認、配分の再検証を合わせて判定する。07-Cで古い承認、処理競合、更新停止とSTEP08接続を統合検証する。

## 9. 完了判定

**07-Aの範囲で完了。** 07-B、07-C、得点計算・回戦保存、正式なEDIT開始には未着手。
