# Phase1の使い方・STEP 5の設計

2026-11-30。Phase1のコンソール版として、札点・役点・回戦得点の計算、回戦保存、累計・順位、修正・削除・再開、プレイヤー管理・代打・個人成績を実装した。
画面はPhase2で追加する。実施結果は[STEP 5テスト報告](step5-test-results.md)を参照。

## 最初の1回戦を試す

JDK 21が必要。プロジェクト直下のPowerShellで実行する。以下は新しい練習用DBを作り、登録IDが1・2・3、試合IDが1となる場合の例。
既存のdb/hanafuda_cards.dbへ練習用データは追加していない。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action init
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action player-add 太郎
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action player-add 花子
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action player-add 次郎
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action game-start 1 2 3
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action round-save .\examples\round-1.json
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database .\build\demo.db -Action summary 1
```

結果はJSONで出力する。第1回戦の得点は枠順に140・-135・-5、累計順位は枠1が1位・枠3が2位・枠2が3位。次の入力回戦は2。
[examples/round-1.json](examples/round-1.json)は入力例。[samples](samples/README.md)はテスト専用で、試合100・人物17～19を前提とするため、実際の登録IDに合わせて使い分ける。

initは新規ファイルにだけ使用でき、同名DBがあれば拒否する。通常操作では指定した既存DBへ接続し、入力したパスにDBがなければ拒否する。
既存の札マスタDBを利用する場合は、Databaseを`.\db\hanafuda_cards.db`に変更し、initを実行せずplayer-addから始める。

## 実物の同じ絵柄の札を入力するとき

2026-12-03追記。48枚は引き続き別々の札IDで管理する。同じ月・同じ絵柄で実物から区別できず、札の種類・札点・採用する全16役での扱いも同じ札は、同等札のうちその回戦で未割当のIDを任意に選んでよい。過去回戦の修正にも同じ規則を適用する。

「同じ絵柄で区別できない札は、該当する未選択の札の中から任意に選択してください。」

ただし、[照合結果と候補ID一覧](phase2-design.md#43-同等札の照合結果と入力規則)に示すとおり、現行の48画像は同月のカス札も枝・花・葉などの配置が異なり、画像上の同等札は0組。似ているだけの札は対応する画像を選ぶ。実物の札セットは未確認であり、候補ID一覧だけで同等札と判断せず、実物も同一絵柄で区別不能な場合だけ適用する。月・札点・役での扱いが違う札への代用や、画像の読込失敗を理由にした任意選択はできない。

Aへ割当済みのIDをBへ重複使用できず、同じ人物内でも同一IDを2回使えない。同等札の別IDが残っていても重複入力はエラーになる。回戦が変わればIDを再使用できる。

Web版ではCは全48IDからA・Bを除いた残りとなる。同等札の枚数が実物と一致すれば区別不能なID差だけでA・Bを入力し直す必要はない。枚数や他の札が違う場合はA・Bを訂正する。画像の読込失敗は再取得して確認する。CLIのJSONは従来どおり3人分の異なる全48IDを指定し、既存の検証・計算・保存処理を使用する。

Aの変更を反映する前に、Bから解除する札と残す札を確認する。取消なら編集中のAを保持する。反映すると重複したIDだけがBから外れる。Bが月に1枚・3枚になった場合はその月を訂正し、Cと3人の取り札を再確認する。Bだけを変更した場合も再確認する。

Web版で第1回戦を保存するには、3人の確認画面で「この内容で確定して計算」を押す。回戦結果には「保存済み」と各担当者の札点・役点・回戦得点が表示される。「加算対象外」の成立役も表示され、その点数は役点に含まれない。次の親枠には、担当者を確認するまで「担当者未確認」と表示する。確認後は同じ操作セッションでその回戦を入力している間、担当者名を表示する。

「累計得点を見る」で枠別の順位・得点と確定数を確認する。「履歴を見る」では各回戦終了時点の累計・順位と担当者の交代を確認できる。回戦番号を選ぶとその回戦の詳細が開く。担当者が交代しても得点は同じ枠に加算する。未登録のうち後に確定回戦があるものは「未登録（欠番）」と表示する。全回戦が確定した試合は「最終結果を表示」で同着を含む優勝枠を確認できる。「新しい試合を始める」は開始画面に戻るだけで、試合はまだ作成されない。

「次回戦へ」で未登録のうち一番小さい回戦番号へ進む。次の親は回戦番号に応じてA・B・Cの順に決まる。前の回戦の札は引き継がない。

再起動後は開始画面で「操作を開始する」を押し、「保存した試合を再開」から進行中の試合を選ぶ。第1回戦をまだ保存していない試合も選べる。終了した試合は履歴や最終結果を確認できる。アプリ終了時の未保存入力は復元されない。

再開時や欠番を埋めて番号が飛ぶ場合は、担当者3人を確認し「この3人で入力へ」を押す。候補は対象番号より前の一番近い確定回戦の実担当者。第1回戦で同じ枠に複数人いる場合は、担当者を選択する。

Aの入力画面から「履歴」「再開」で移動したときは、同じ操作セッション内で「入力へ戻る」を選ぶと選択中の札を確認できる。別の試合で入力する場合は、今の入力を破棄してよいことを確認し「準備成功後に切り替える」を押す。取消や準備失敗では今の入力が残る。

Aの入力画面の「代打」から枠を選び、有効な未所属者を代打にするか、同じ枠の有効な所属者に戻せる。「選ぶ」で変更内容を確認し、「この担当者で次回戦へ」を押す。「変更なし」や取消では入力と確認を維持する。AかBの交代時はその人の札と保留入力を解除し、Cの交代時はA・Bの札を残す。交代後は担当者を確認し、Cと3人の取り札を再確認する。

所属は代打登録時に保存され、まだ出場していない人も試合中は改名・無効化できない。実際の出場と個人成績は回戦の確定時に記録され、枠の累計と親の順番は引き継がれる。再起動後は未保存の交代予定を復元しない。再開時の担当者確認で必要な人を選び直す。登録時の応答が途切れた場合は再送せず、開始画面の操作状況から所属と入力を確認する。

保存済み回戦を訂正するには、Aの入力画面で「修正」を押して回戦を選ぶ。終了した試合でも、試合履歴の「回戦詳細・修正・削除」で回戦を選び「この回戦を修正」から進める。各枠で当時の担当者を選び、「この3人で回戦を修正する」を押す。既に同じ枠に所属している人なら無効化済みでも選べる。担当者を替えても、その枠の取り札は残る。

保存済みのA・Bを訂正し、残りのCと3人の札を確認して「第○回戦を更新する」を押す。得点と役が再計算され、入力画面から始めた場合は元の入力、履歴から始めた場合は更新した回戦の詳細に戻る。応答が途切れたら再送せず、開始画面の直近の保存状況を確認する。

「修正を取り消す」では修正中の入力だけを破棄する。過去の担当者を訂正しても、継続できる次回戦の予定担当者と札は変わらない。入力を継続できない場合は、破棄に同意して更新に成功した後に限り、未保存の入力を破棄する。

試合履歴で回戦を選び「この回戦を削除」を押すと、対象の試合、回戦、各枠の担当者・得点・役と削除後の入力番号を確認できる。削除は取り消せない。入力中の番号が変わる場合や予定担当者を維持できない場合は、さらに未保存入力の破棄を確認する。確認中の取消では元の札が残る。応答が途切れたら再送せず、開始画面の「直近の回戦削除の操作状況を確認」から試合履歴を開く。

削除後も後続回戦の番号、親と実担当者は変わらない。最も小さい未登録番号から再開して、3人の担当者を確認する。第1～4回戦のうち第2回戦を削除した場合、第2回戦の候補は第1回戦の担当者となる。第2回戦を埋めて第5回戦に進むと、第4回戦の担当者が候補になる。全回戦を削除した場合も同じ試合の第1回戦から入力できる。

**個人成績・役履歴を確認する**

開始画面で登録番号を確認し、その人の「個人成績・履歴」を押す。無効化した人は「無効化済みプレイヤーも表示する」を選ぶ。試合履歴、累計、最終結果でも担当者の名前から参照できる。同名の人は登録番号で区別する。改名した場合、上部には現在名、履歴にはその試合の参加時の名前が表示される。

通算平均はこのPCで本人が担当した全確定回戦の合計得点を担当数で割った値。代打や取り札0枚の回戦も含む。出場がなければ合計0点、平均は「未算出」。出場して平均が0点の場合は「0.0点／回戦」。所属だけの試合には「担当なし」と表示される。試合参加一覧の試合番号を押すと履歴、回戦番号を押すとその回戦の詳細が開く。

「役別集計」で成立回数と実際に点を加えた回数を比較し、「役明細」で各回戦の所定役点と加算区分を確認する。修正・削除後は成績を開き直す。保存結果が不明なときは再送せず操作状況を確認する。再起動後は人物一覧と試合履歴から現在の記録を確認し、表示された成績だけで以前の操作の成否を決めない。

回戦結果のURLを控えておくと、同じDBで再起動した後も確認できる。試合番号1の第1回戦は `http://127.0.0.1:8080/games/1/rounds/1`。ポート、試合番号、回戦番号を利用環境に合わせる。人物一覧に戻ると保存後の通算平均を確認できる。

## コマンド一覧

### DBとロックファイルのリンク・外部変更について

ハードリンクを使ったDB管理はサポート対象外です。既存DBのリンク数が1と確認できない場合は利用を拒否します。Windowsでは標準のfsutilによるリンク列挙、LinuxではJavaのunix:nlink属性を使用し、取得不能でも停止します。別DBへ自動切替えしません。アプリ稼働中に外部ツールでDB・親ディレクトリ・ロックファイルのハードリンク作成、移動、削除、置換を行わないでください。ロックファイルを削除して競合を回避しないでください。本アプリの協調OSロックは外部SQLiteツールの直接更新を完全には禁止しません。対象アプリ・CLI等を終了し、必要なら起動元で示されたパスと権限を確認してから新たに実行してください。

### Phase2 Web版との併用方針（STEP05-3で共通ロックを実装）

共通OSロックの契約では、Webはuser.home直下のLifecycleProcessLockを取得してから、対象DBのDatabaseProcessLockを取得し、両方を終了まで保持する。DB保存先が違っても別Web・専用復旧コマンドは同時に利用できない。通常CLI更新は管理記録を参照・変更せずDB別ロックだけを取得し、Webの同一DBは拒否、別の開発用・テスト用DBは利用可能。真の読取り専用CLIは両ロックなしで利用する。現行Phase1 CLIの更新入口にもDB別OSロックを実装済み。専用復旧コマンド等の現在の実装範囲は[最新状態](phase2-current-status.md)、接続設計は[Phase2システム設計12.1.1](phase2-design.md#1211-webcli共通のdbプロセスロック)を参照。

- Web起動中の同一DBへの`init`、人物登録・改名・無効化、試合開始、回戦保存・修正・削除、代打、その他の更新・復旧はCLI側で拒否し、Webアプリケーションを終了してから実行するよう案内する。CLI更新が先なら同一DBのWeb起動を拒否する。ロック取得失敗時はDBを変更しない。
- `players`・`games`・`game`・`resume`・`round`・`summary`・`stats`等は、DBを作成・修復等で変更しない読取り専用操作として許可する。Webが使用していない別の開発用・テスト用DBへのCLI更新も可能とする。
- 相対パス・絶対パス等で同じDBを指定した場合も共通ロックを使う。ロックファイルの存在だけで使用中とは判断せず、終了・異常終了後にOSロックが解放されれば利用できる。ブラウザを閉じるだけではWebアプリケーションは終了しない。
- **Web起動中はA5:SQL Mk-2等の外部ツールから直接DBを更新しない。** 共通ロックは本アプリのWebとCLIの排他を目的とし、外部ツールの直接更新まで完全に禁止する仕組みではない。

### Web版の操作セッションと保存結果が不明な場合の対応

プレイヤー管理・試合開始・回戦の保存や修正・削除・代打の応答が途切れた場合、同じブラウザの開始画面から直近の操作状況を確認できる。以前の操作や再起動前の操作の記録は残らないことがある。

- 通常操作は同時に1つの操作セッションだけで行い、同じブラウザのタブは共有する。S01の「操作を開始する」で取得し、未取得・別所有では読取り専用とする。「操作セッションを終了する」は未保存入力があればD04、取消なら維持。EDIT中は先に修正取消／完了を行う。操作終了はWeb本体終了ではなく、サーバー・両OSロックは終了しない。
- 無操作期限は取得時の時刻、以後は所有者による正当な通常POSTの処理終了時刻から30分。入力値の検証エラー・rollback確認済み失敗も更新するが、ブラウザ内だけの札選択・解除、GET・画像取得・手動照会、古いフォーム・不正要求・別所有の拒否では延長しない。HTTPセッションのアクセス時刻と別管理し、自動延長通信・定期POST・残時間のリアルタイム表示は追加しない。
- 30分以上で通常失効すると旧フォーム・未受付トークン・NEW／EDITをまとめて整理し、未保存入力は失われる。画面に選択が残っていても自動保存・復元しない。S01で新セッションを取得し、保存済み試合から再開する。IN_PROGRESSは期限で中断せず、UNKNOWN・recoveryRequired・反映失敗は期限による解除・所有切替えをせず既存の再起動復旧を行う。
- アプリ内の更新処理は同時に1件。処理中の別要求は直ちに拒否され、待ち行列や後からの自動実行はしない。処理後に最新画面を確認し、必要な操作だけを明示的に行う。処理中のブラウザ終了・セッション失効で、サーバーの処理・ロック・操作記録は解除されない。
- DB更新はサーバー発行の操作トークンを使用し、CSRFとは別に管理する。直近に保存成功した同じ要求の再送は保存済み結果を案内するが、古いトークン・古いフォームは実行しない。操作記録を確認できない場合も、未保存とは限らない。発行済み未受付と表示されただけでは再試行せず、画面の専用取消で旧要求を失効させた後に新しいフォームへ進む。受付済みならその取消では巻き戻せない。
- 応答が途切れた場合は再送せず、3人の確認画面の「保存状況を確認」を開く。受付後の直近の回戦保存は、同じ操作セッションの開始画面からも手動で照会できる。照会は保存や入力状態の反映を実行しない。試合番号が分かれば再起動後も `/games/試合番号/history` から記録を確認できる。表示された行だけで操作の成否を判断しない。
- rollbackと処理終了を確認した失敗なら入力を保持し、最新フォームの新しいトークンで再試行する。保存成功後の表示失敗は表示だけを再取得する。コミット後のメモリ反映失敗ではDB更新・反映だけを繰り返さず、全更新を停止して再起動へ進む。
- 結果不明が解消しなければ、再送・新規更新を止める→必要に応じ手動照会→サーバープロセスを終了→旧プロセス・DB接続・共通ファイルロックの解放確認→同じ既存DBで再起動→S00検証→人物一覧・回戦結果を利用者が確認→必要な場合だけ新しい明示操作で再開する。通常終了できない場合は起動元／OSの手順で終了し、旧プロセスの消滅を確認する。

ブラウザを閉じたこと、照会タイムアウト、時間経過、DB行の不在だけでは処理終了・rollbackを判断しない。再起動後は旧セッション・旧トークン・旧フォームを使用せず、未確定入力・操作記録の復元は保証しない。記録消失後の以前の成否を完全自動判定せず、同名人物・同一参加者の試合を自動再作成・削除・統合しない。成否不明のまま同じプロセスで更新を再開する入口は設けない。

この案内は通常の保存要求の結果不明を対象とする。DBの初期化・復元・利用管理記録の失敗は、既存の[起動時復旧設計](phase2-design.md)に従う。詳細な操作制御は[Phase2設計第6・9章](phase2-design.md#6-入力状態と戻り先)を参照。

### Web版の入力切替・人物確認・担当者

- 通常入力のS02～S05では「開始画面へ／操作終了へ」で現在の選択・保留入力を送ってS01へ戻る。移動のために月別枚数を0・2・4枚へ直す必要はなく、戻るだけでNEWを破棄しない。EDITは先に修正取消／完了を行う。入力画面には「サーバーへの入力操作が30分間ない場合、操作セッションが終了します。画面内だけでの札の選択は、有効期限を延長しません。」と案内する。
- 別の新規試合を始めるD04は、作成成功後の入力置換への同意。取消・入力エラー・受付拒否・rollback確認済みDB失敗では元の試合・回戦・担当者・札／保留入力・有効確認・基準・戻り先を維持する。コミット・操作記録・新NEW準備成功後だけ1枠を置換し、同時に2件のNEWを利用可能にしない。UNKNOWNは旧入力凍結、コミット後の反映失敗は全更新停止・再起動とし、新試合を削除・再作成しない。保存済み別試合への再開も切替先検証・準備成功前に旧NEWを破棄しない。
- S01の「無効化済みプレイヤーも表示する」は初期オフ。チェック時は参加履歴なしも含め全人物の登録番号・現在名・有効状態・担当確定数・平均と成績／履歴入口を表示する。無効化済みの新規試合選択・改名・再削除・S12新規代打／通常復帰は不可で、再有効化しない。表示切替だけでは未送信の参加者ID・枠順・回戦数、NEW、操作所有・期限を変更しない。
- 人物無効化の結果が不明だった場合は、再起動・S00検証後にこの全人物表示で対象player_id・現在名・有効状態を確認できる。現在DBの読取りであり、過去操作の成否を自動確定したり、更新停止を解除・操作を再実行したりしない。現行Phase1では既存のplayers allとstats等を利用できる。
- S12は未所属の有効人物を対象枠へ新規代打登録、同じ枠の有効所属者を通常復帰として選べる。別枠・無効化済み・未知IDは不可。同じ予定担当者なら変更なしで札・保留入力・有効確認を維持する。再開・欠番入力で同枠既存所属者を確認する場合だけ、無効化済み・出場0件も選択可能。自動有効化や別枠移籍はしない。
- 新NEWの基本候補は、入力対象番号より前の最大確定回戦の実担当者とする。2回戦を再登録して5回戦へ進む例では4回戦の担当者を使い、最後に保存した2回戦を使わない。通常連続進行のS02確認・代打は維持し、再開・非連続番号・前方確定なし・候補不明・削除後再確認では3人のPOST確認後に入力する。前方確定なしは同枠所属者から選び、後続担当者を自動確定しない。新試合直後のS01で確認済み3人は維持する。
- 確認済みの有効NEWは履歴参照・再読込・過去回戦修正だけで担当者を自動変更せず、札を別回戦へ流用しない。親枠は第1・4・7・10がA、第2・5・8・11がB、第3・6・9・12がCの固定順とし、担当者候補・代打・保存順・欠番で変更しない。

期限切れ時は開始画面で「操作を開始する」を押し、「保存した試合を再開」で対象を選ぶ。3人の札を確認しただけで未保存の入力は失効後に復元できない。保存済みの回戦と個人成績は操作を開始する前でも確認できる。

### Phase1 CLIの操作

すべてrun.ps1の`-Action`以降に指定する。登録で返されたIDを使用する。

| Actionと引数 | 内容 |
|---|---|
| init [project-root] | 新規DBへ札マスタ・既存の8テーブルDDLを一括適用 |
| player-add 名前 | プレイヤー登録。前後空白を除去、1～255文字、同名可 |
| players [all] | 通常は有効な候補。allなら無効化済みも含む |
| player-rename 人物ID 名前 | 進行中試合への所属がない人物のマスタ名を変更。過去の試合の固定名は変更しない |
| player-disable 人物ID | 進行中試合への所属がない人物を無効化し、新規試合・代打・通常復帰の候補から除外。履歴は残す |
| game-start 人物1 人物2 人物3 [回戦数] | 選択順に枠1・2・3を割当。回戦数は3/6/9/12、初期12 |
| games | 試合一覧。開始日時の降順、同時刻はID降順 |
| game 試合ID | 予定回戦数、状態、確定数、次の入力番号、所属履歴 |
| resume 試合ID | 保存済みの回戦と累計を読み出す。試合選択だけではDBを変更しない |
| substitute 試合ID 枠番号 人物ID | 回戦間の代打登録・同じ枠への復帰。別枠移籍は拒否 |
| round-save JSONパス | 最小の未登録番号へ3人分の回戦を保存 |
| round-replace JSONパス | 既存回戦を全員分再計算して置換。終了済み試合でも可 |
| round-delete 試合ID 回戦番号 yes/no | yesで削除、noで取消。残りの回戦番号は変更しない |
| round 試合ID 回戦番号 | 担当者・固定名・取り札・札点・成立役・加算役・役点・回戦得点 |
| summary 試合ID [最終回戦番号] | 指定番号以下の保存済み回戦、3枠の累計と競技順位 |
| stats 人物ID | 担当確定回戦数・合計・平均・参加履歴・成立役回数・加算役回数・明細 |

### 進行中試合の所属者の名前変更・削除

DBに保存された進行中試合（IN_PROGRESS）へ1件でも所属している人物は、名前変更・論理削除（無効化）ができない。第1回戦未確定、代打登録だけで出場0件、交代後の元人物、アプリ終了前に開始した未完了試合の所属者も対象。現在表示している試合や確定回戦への出場実績では判断しない。拒否時は「進行中の試合に参加しているため、このプレイヤーの名前を変更できません。」または「このプレイヤーを削除できません。」と進行中試合IDを標準エラーへ表示し、終了コード1でDBを変更しない。

所属する全試合が終了すれば変更できる。一部が終了しても別の進行中試合があれば制限は続き、終了済み試合の回戦削除で進行中へ戻れば再び制限される。試合途中の放棄・中止・強制終了・試合全体削除の機能はないため、未完了試合へ所属している限り制限が続く。試合作成前に参加者として選択しただけでは対象にならない。

人物・成績・履歴の参照、得点計算・回戦保存・修正・削除、集計、有効人物の別試合参加・代打・復帰、新規人物登録は従来どおり利用できる。同名でも別のplayer_idは別人物として判定する。

終了後に無効化してから回戦削除で再開する場合や現行version 1 DBの無効化済み既存所属者は、その試合・同じ枠の既存所属者として再開時や欠番入力時の担当者に指定できる。Phase1ではJSONにその担当者IDを指定する。これは`substitute`による新規代打・通常復帰とは別で、無効人物は新規試合・新規代打・通常復帰へ選べない。所属・固定名・成績を維持し、人物を自動有効化しない。過去回戦の担当者訂正も同じ試合・同じ枠の登録済み人物に限り、未所属者の加入は自動実行しない。

2回戦以降はJSONのgameId・roundNo・playerId・cardIdsを実際の取り札に合わせて指定する。
予定回戦数（3・6・9・12）の全番号が保存されるとCOMPLETEDとなり、次回戦と次回戦の親は出力しない。
途中の回戦を削除するとIN_PROGRESSへ戻り、最小の欠番を次の入力番号とする。修正後の累計と順位は再計算される。
同点は1位・1位・3位の競技順位で、1位の枠が複数あれば同着優勝。最終集計のwinningSeatsに優勝した全枠、changesに確定回戦から復元した担当者の交代経過を出力する。未確定0回戦の順位と、出場0回戦の個人平均はnull（未算出）。
平均は小数のままJSONへ出力し、Phase1では表示用の丸めを行わない。手入力画面のレイアウトはPhase2で定める。
エラーは標準エラー出力へ通知し、終了コード1で終了する。JSON出力はUTF-8。

## 保存と集計の仕組み

| 実装 | 責務 |
|---|---|
| [Main](src/main/java/jp/hanaawase/Main.java) | コンソールの引数受付とUTF-8 JSON出力 |
| [RoundJsonReader](src/main/java/jp/hanaawase/io/RoundJsonReader.java) | 必須項目・型・構文・重複JSONキー・余分なルート値の検出 |
| [GameService](src/main/java/jp/hanaawase/persistence/GameService.java) | 試合・担当者管理、計算と保存、履歴・集計・個人成績 |
| [SqliteDatabase](src/main/java/jp/hanaawase/persistence/SqliteDatabase.java) | 接続・FK有効化・トランザクション・新規DB初期化・札マスタ取得 |
| [GameModels](src/main/java/jp/hanaawase/persistence/GameModels.java) | プレイヤー・参加者・回戦結果・累計・個人成績の返却値 |

保存はBEGIN IMMEDIATEで書込権を確保してから、試合・番号・所属を読み直す。同時に同じ回戦を登録しても二重確定しない。
既存の[Java計算処理](scoring-design.md)をDBの札マスタで呼び出し、外部入力の得点は保存しない。
回戦1件・結果3件・取り札48件・全成立役（加算対象外も含む）・試合状態を同じトランザクションに記録する。
保存内容を取り札から検算し、個人別の値・役の適用フラグまで一致した後にコミットする。途中の失敗は全件ロールバック。
修正では当該回戦の結果・札・役を全件入れ替え、削除ではFKのCASCADEで関連行を消す。試合状態も同時に更新する。

累計・順位・個人平均・役回数は専用テーブルへ保存せず、最新の確定回戦から算出する。
枠ごとの試合成績と、実際に担当した人物の個人成績を分けている。
個人得点・回戦数・平均はround_results単独から取得し、札・役・歴代担当者をJOINした行増殖で集計が膨らまないようにしている。
履歴を読む際も、結果3人・48枚・個人別の保存得点・成立役が一致するか検査し、不完全な保存データを黙って集計しない。

アプリを終了しても、確定回戦は同じDBから再開できる。入力途中の札や次回戦の予定担当者は保存しない。
各回戦の親枠は最初からA→B→C→A→…の順で固定されている。第1・4・7・10回戦はA、第2・5・8・11回戦はB、第3・6・9・12回戦はC。得点・同点にかかわらず、その回戦の親枠の担当者が親を務め、代打・復帰でも順序は変わらない。修正・削除・再開や未登録状況によって、この割当てを変更しない。親枠の参照と、新規入力する回戦の選択は別の処理である。担当者確認前の人物は候補として扱う。親そのものはDBへ保存しない。

2026-12-03にCLIを含む実装と追加55件の検証を完了した。共通処理は[DealerRotation.seatNo](src/main/java/jp/hanaawase/rules/DealerRotation.java)で、DB・CLIに依存せずPhase2からも直接利用できる。

### 親情報のJSON出力

試合情報（`game-start`・`game`・`games`・`substitute`の返却値、保存・集計・再開・修正・削除結果の`game`）に、次の入力対象を示す`nextRoundNo`と、その回戦にあらかじめ固定された親枠を示す`nextDealer`を出力する。例：`"nextRoundNo": 2, "nextDealer": {"roundNo": 2, "seatNo": 2}`。次回戦の人物は未確認なので、名前・人物ID・候補を出力しない。`participants`は所属履歴であり、次回戦の担当者確定情報ではない。

全予定回戦確定時は`nextRoundNo`・`nextDealer`の両プロパティを省略する（Javaのアクセサーはnull）。範囲指定の集計でも、次回戦は試合全体の未登録番号から決める。

保存済み回戦（`round`、保存・集計・履歴等の`rounds`）には`dealer`を出力する。例：`"dealer": {"seatNo": 1, "playerId": 1, "nameAtGame": "太郎"}`。対象回戦の実担当者と試合参加時の固定名を使用し、担当者訂正時は更新後の回戦記録を反映する。親情報は読み出し時に算出し、DBには保存しない。

旧`RoundView.nextDealerCandidates`は廃止した。得点計算の`RoundResult.highestScorers`は最高得点者情報として維持する。サンプル期待値も旧名を`highestScorers`へ変更し、親候補としては扱わない。

## DBの手動バックアップと復元

現行の対応DBは `user_version=1` の8テーブルです。第1～6節で取得と復元、第6.1節で復旧専用コマンドと通常起動後の確認を扱います。

### 1. 対象と現在利用できる範囲

バックアップは**使用中のSQLite DB全体**を対象にする。8テーブルに保存したプレイヤー、試合、担当者、確定回戦、取り札、得点、成立役をまとめて保護する。累計・順位・個人成績は復元した確定回戦から再集計する。未保存の札選択・予定担当者はDBに含まれず、画像本体・アプリ・ソースコードもDBとは別に保管する。GitHubへのソースコードのプッシュは、使用中DBのバックアップにはならない。

| 利用するもの | 操作 |
|---|---|
| SQLite・PowerShell | 全接続停止後の手動バックアップ、検査、未使用パスへの復元、取得・復元記録の保存 |
| Phase1 CLI | 人物・試合・回戦・成績の照合、保存した試合の再開 |
| Phase2 JAR | 初期化再試行、管理記録修復、検証済み復元先の正式登録、その後の通常起動・S00確認 |

ここでは自動バックアップや専用画面を追加しない。Windows PowerShell 5.1以降で、同じPowerShellウィンドウを使って順に操作する。異常が出たら後続へ進まない。

### 2. 使用中のDB・設定・利用管理記録の場所を確認する

| 対象 | 保存先・確認方法 |
|---|---|
| Phase1のDB | `run.ps1`の`-Database`は必須で、既定DBの自動選択はない。実際に実行したコマンド・起動用スクリプトを確認する。`db/hanafuda_cards.db`はリポジトリ内の開発用DB、冒頭の練習例は`build/demo.db`。どちらが実際の記録先かは実行時の指定で決まる |
| Phase2の既定DB（設計） | Javaの`user.home`配下の`.hanaawase/data/hanaawase.db`。通常のWindows環境の例は`C:\Users\利用者名\.hanaawase\data\hanaawase.db`。開発用DBを自動的にコピー・選択しない |
| Phase2の手動指定（設計） | 起動引数・設定の`hanaawase.database-path`を確認する。明示指定→利用管理記録の現在DB→既定パスの順で解決し、利用不能でも別候補へ自動切替えしない。起動時の対象パス表示も照合する |
| Phase2の利用管理記録（設計） | 同じ`user.home`配下の`.hanaawase/config/database-state.json`。現在・過去のDBパス、初期化・通常利用・復旧状態、処理ID等を保持し、DB不在を初回と誤認することを防ぐ。DBを別パスにしてもこの保存先は変えない |
| Phase2の管理記録用ロック（設計） | `user.home/.hanaawase-lifecycle.lock`。Windows例：`C:\Users\利用者名\.hanaawase-lifecycle.lock`。DB保存先によらず固定し、`.hanaawase`作成前に取得する。Webと利用管理記録を扱う専用復旧コマンドを単一起動にする |
| Phase2のDB別ロック（設計） | 正規化したDBの隣の`<DBファイル名>.lock`。同じDBのWeb／通常CLI更新を排他にする。Web・専用復旧コマンドは管理記録用→DB別の順に取得する |
| その他の設定 | 使用した起動スクリプト・ショートカット・設定ファイルを、保存場所とともに控える。DBパス設定はDB内のテーブルではない。Phase2の設定ファイル名・配布時の配置は実装時の案内で確認し、未確定のファイル名を前提にしない |

Javaのホームディレクトリは次で表示して確認できる。PowerShellのユーザーフォルダーと異なる場合はJavaの値を基準にする。

```powershell
java -XshowSettings:properties -version 2>&1 | Select-String 'user.home'
```

バックアップ・復元の前に、以下の値を**実際の使用先**へ置き換える。相対パスは現在の作業ディレクトリ基準なので、解決した絶対パス・サイズ・更新日時を確認する。存在しないDBを作る`init`は使わない。

次のコードは存在するDBの確認用。利用済みDBが不在の復旧では実行せず、保全した管理記録・設定・ログから元DBの絶対パスを確認して控え、残存関連ファイルと資料を保全して第6節へ進む。元DBが存在するように空ファイルを作ったり、別のDBを元対象に見立てたりしない。

```powershell
$ErrorActionPreference = 'Stop'
$dbPathInput = '.\build\demo.db'  # 例。実際の-Database指定先等へ変更する
if (-not (Test-Path -LiteralPath $dbPathInput -PathType Leaf)) { throw '対象DBがありません。保存先を確認してください。' }
$dbPath = (Resolve-Path -LiteralPath $dbPathInput).ProviderPath
Get-Item -LiteralPath $dbPath | Select-Object FullName, Length, LastWriteTime
```

Phase2利用時は、停止後に利用管理記録・ログ・設定・起動引数も日時別の保管先へ別途コピーし、元DB・失敗対象パス・失敗処理IDと対応付けて保管する。不在・破損の記録もその事実と残存物を残す。これは復旧判断の資料であり、古い管理記録を原本へ上書きする指示ではない。管理記録を削除・手動書換えしてFAILEDを回避しない。

どちらのロックファイルも残っているだけでは利用中・異常・過去DB利用とは判断しない。OSロックの実際の取得可否で判定し、手動削除・移動で起動制御を回避しない。異常終了後もOSがロックを解放するため、残存ファイルだけを理由に削除しない。取得不能・権限不足は対象パスと原因を確認し、他の利用終了後に再実行する。起動エラー表示のために管理記録へFAILEDを書き込む設計ではない。

### 3. 事前準備と全接続の停止

検証とSQLiteによる取得には、別途SQLite公式のWindows用コマンドラインツール`sqlite3.exe`が必要。アプリのSQLite JDBCだけではこの実行ファイルは提供されない。[公式配布元](https://www.sqlite.org/download.html)から使用PCに合うツールをあらかじめ用意し、以下のパスを変更する。VACUUM INTOはSQLite 3.27.0以降で利用できる。ツール導入後の本手順にネット接続は不要。Phase1で記録を確認する際も、JDK 21とビルド用の依存ライブラリを事前にローカルへ用意する。

```powershell
$sqlite = 'C:\Tools\sqlite\sqlite3.exe'  # 用意した実行ファイルの絶対パス
if (-not (Test-Path -LiteralPath $sqlite -PathType Leaf)) { throw 'sqlite3.exeを先に用意してください。' }
& $sqlite -version
if ($LASTEXITCODE -ne 0) { throw 'SQLiteツールを起動できません。' }
```

1. 保存処理の完了を確認する。処理中・結果不明なら先に状況照会・既存の復旧手順で処理終了を確認し、実行中のままコピーしない。未確定入力はバックアップ対象にならない。
2. Webアプリ本体、CLI、A5:SQL Mk-2等のDB操作ツールを正常終了する。ブラウザを閉じるだけではWeb本体は終了しない。Webは起動元の終了操作（ターミナル起動ならCtrl+C等）で終了ログ・処理終了を確認し、起動時に確認したPID・JAR／コマンドラインに対応するJavaプロセスがタスクマネージャーから消えたことも確認する。他のJavaアプリを一括終了しない。旧処理・DB接続の終了が確認できなければ停止し、作業完了まで再起動しない。
3. 前節の実際のDBパスを確認する。コピー中の排他をファイルの有無だけで証明することはできない。終了を確認できなければ取得を中止する。Phase2の共通ロックをSQLiteツールが自動取得するとは扱わない。
4. DBの隣の`-wal`・`-shm`・`-journal`も確認する。残存時は本体だけを無条件にコピーせず、次節Bを使う。関連ファイルを手動削除したり、元DBと別DBのjournalを混ぜたりしない。

[SQLite公式の破損防止説明](https://www.sqlite.org/howtocorrupt.html#backup_or_restore_while_a_transaction_is_active)に従い、通常のファイルコピーは全接続終了と関連ファイルの状態確認を条件とする。

### 4. 日時付きバックアップを作る

保存先は使用中DB・ソースコードのディレクトリと分ける。次の例はWindowsユーザーフォルダー内。既存バックアップと同名なら中止し、別の日時・保存先を指定する。

```powershell
$backupDir = Join-Path $env:USERPROFILE 'HanaawaseBackups'
[System.IO.Directory]::CreateDirectory($backupDir) | Out-Null
$backupStamp = Get-Date -Format 'yyyyMMdd_HHmmss'
$backupPath = Join-Path $backupDir ('hanaawase_' + $backupStamp + '.db')
if (Test-Path -LiteralPath $backupPath) { throw '同名のバックアップがあります。上書きせず別名にしてください。' }
$sidecars = @('-wal','-shm','-journal') | ForEach-Object { $dbPath + $_ } | Where-Object { Test-Path -LiteralPath $_ }
$sidecars | ForEach-Object { Get-Item -LiteralPath $_ } | Select-Object FullName, Length, LastWriteTime
```

**A：正常終了を確認でき、関連ファイルが一つもない場合のコピー**

全接続が終了し、未反映WAL・復旧を要するjournalがないことを確認できた場合だけ実行する。関連ファイルが残る場合は、サイズが0でもBへ進む。コピー先が既存なら必ず失敗する指定にする。

```powershell
if (@($sidecars).Count -ne 0) { throw '関連ファイルがあります。Aを中止し、Bで一式を保全してください。' }
[System.IO.File]::Copy($dbPath, $backupPath, $false)
$backupMethod = 'stopped-file-copy'
```

**B：関連ファイルが残る場合、またはSQLiteで整合したスナップショットを取得する場合**

すべての接続を停止した状態で、元のDBと関連ファイルを同じ時点の一式として新規ディレクトリへコピーする。これは復旧用の作業コピーであり、まだ検証済みバックアップではない。元のDB・関連ファイルはその場所に保全する。以下の関数は、復元前の現在DBの保全にも使用する。

```powershell
function Copy-StoppedDbSet {
    param([string]$SourceDb, [string]$NewDirectory)
    if (-not (Test-Path -LiteralPath $SourceDb -PathType Leaf)) { throw '保全元DBがありません。' }
    if (Test-Path -LiteralPath $NewDirectory) { throw '保全先は未使用のディレクトリにしてください。' }
    [System.IO.Directory]::CreateDirectory($NewDirectory) | Out-Null
    $dbLeaf = [System.IO.Path]::GetFileName($SourceDb)
    foreach ($suffix in @('', '-wal', '-shm', '-journal')) {
        $part = $SourceDb + $suffix
        if (Test-Path -LiteralPath $part -PathType Leaf) {
            [System.IO.File]::Copy($part, (Join-Path $NewDirectory ($dbLeaf + $suffix)), $false)
        }
    }
}
```

上のブロックは関数の定義だけで、ファイルをコピーしない。Aで取得した場合も、復元前の一式保全に使うときはこの定義を先に実行する。Bで取得する場合は続けて次を実行する。

```powershell
$workDir = Join-Path $backupDir ('work_' + $backupStamp)
Copy-StoppedDbSet -SourceDb $dbPath -NewDirectory $workDir
$workDb = Join-Path $workDir ([System.IO.Path]::GetFileName($dbPath))
if (Test-Path -LiteralPath $backupPath) { throw '出力先が既にあります。上書きしません。' }
$backupSqlPath = $backupPath.Replace('\', '/').Replace("'", "''")
& $sqlite -bail $workDb "VACUUM INTO '$backupSqlPath';"
if ($LASTEXITCODE -ne 0) { throw '取得失敗です。出力を成功扱いせず、元DBと作業コピーを保持してください。' }
$backupMethod = 'vacuum-into-from-stopped-copy'
```

SQLiteが作業コピーのWALを読み、必要なjournal復旧を行ってから別ファイルを生成する。作業コピーの関連ファイルはSQLite自身が処理するため、手動削除しない。失敗・破損・ロックエラー時は停止し、元DB・一式・不完全な出力を保持して別名で対応を検討する。元DBへ復旧SQL・checkpoint・VACUUMを直接実行する手順ではない。

VACUUM INTOは元と同じ論理内容を持つ新しいDBを作り、中断時は出力が不完全になる可能性があるため、次節の検証が必要。[SQLite公式VACUUM INTO](https://www.sqlite.org/lang_vacuum.html#vacuum_with_an_into_clause)を参照。SQLiteの[Backup API](https://www.sqlite.org/backup.html)を使うツールも取得方法の選択肢だが、保存先を上書きするツールもあるため、利用する場合は新規保存先への出力と成功確認を必須とする。本アプリにBackup APIの専用コマンドはない。

### 5. バックアップの検証と記録

作成したバックアップを読取り専用で検証する。`-readonly`を使い、指定間違いで空DBを作成しない。SQLiteの終了コード0だけでは検証合格ではなく、各結果を確認する。次のSQLは現行の`user_version=1`・8テーブル用。新規取得時も第6節での再検査時も、まず次の定義を実行する。このブロックだけではファイルを書き込まない。

```powershell
$checkSql = @'
PRAGMA quick_check;
PRAGMA integrity_check;
PRAGMA foreign_key_check;
PRAGMA user_version;
SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name;
SELECT COUNT(*) AS card_count, SUM(points) AS master_points FROM cards;
SELECT month, COUNT(*) AS card_count FROM cards GROUP BY month ORDER BY month;
SELECT COUNT(*) AS player_count FROM players;
SELECT COUNT(*) AS game_count FROM games;
SELECT g.game_id, g.total_rounds, g.status, COUNT(r.round_no) AS confirmed_rounds
FROM games g LEFT JOIN rounds r ON r.game_id=g.game_id GROUP BY g.game_id ORDER BY g.game_id;
SELECT COUNT(*) AS round_count FROM rounds;
SELECT COUNT(*) AS result_count FROM round_results;
SELECT COUNT(*) AS captured_count FROM captured_cards;
SELECT COUNT(*) AS yaku_count FROM round_yaku_results;
SELECT r.game_id, r.round_no,
 (SELECT COUNT(*) FROM round_results x WHERE x.game_id=r.game_id AND x.round_no=r.round_no) AS result_count,
 (SELECT COUNT(*) FROM captured_cards c WHERE c.game_id=r.game_id AND c.round_no=r.round_no) AS captured_count,
 (SELECT SUM(card_points) FROM round_results x WHERE x.game_id=r.game_id AND x.round_no=r.round_no) AS card_points,
 (SELECT SUM(round_score) FROM round_results x WHERE x.game_id=r.game_id AND x.round_no=r.round_no) AS score_total
FROM rounds r ORDER BY r.game_id, r.round_no;
'@
function Write-HanaawaseCheckReport {
    param([string]$Database, [string]$ReportPath)
    if (-not (Test-Path -LiteralPath $Database -PathType Leaf)) { throw '検証対象がありません。' }
    if (Test-Path -LiteralPath $ReportPath) { throw '検査ログが存在します。未使用の保存先を指定してください。' }
    $checkOutput = & $sqlite -readonly -bail -header -column $Database $checkSql
    if ($LASTEXITCODE -ne 0) { throw 'DB検証の実行に失敗しました。バックアップ合格ではありません。' }
    $checkOutput | Out-File -LiteralPath $ReportPath -Encoding utf8 -NoClobber -ErrorAction Stop
    $checkOutput
}
```

**新規取得時だけ**、バックアップと対になる取得時ログを次のように保存する。第6節ではこの行を実行せず、同節の別の保存先を使う。

```powershell
Write-HanaawaseCheckReport -Database $backupPath -ReportPath ($backupPath + '.checks.txt')
```

| 確認対象 | 合格条件・確認方法 |
|---|---|
| DB・外部キー | quick_checkとintegrity_checkがそれぞれ`ok`、foreign_key_checkの違反行が0件。quick_checkだけでは全インデックス・UNIQUE等の検証を代替しない |
| 版・テーブル | user_versionが現行は`1`。テーブル一覧は`cards, captured_cards, game_players, games, players, round_results, round_yaku_results, rounds`の8個。版番号だけで互換性を断定しない |
| 札マスタ | 48枚・札点総計264、各月4枚。札ID・名前・画像対応は既存マスタとも照合する |
| 人物・試合・回戦 | 控えていたプレイヤー・試合ID・日時・予定数・状態・確定回戦数と一致する。0件は元から記録がない場合だけ正常で、復元成功の証拠にしない |
| 結果・取り札・役 | 各確定回戦は結果3件・取り札48件・札点264・回戦得点総和0。成立役数は回戦により0件以上で、固定件数を要求しない。個人別得点・取り札配分・成立役と適用フラグは次節のアプリ読取りで検算する |
| 累計・順位・個人成績 | 専用保存テーブルはない。次節で確定回戦から再取得し、取得時点の既知の記録と照合する |

異常が一つでもあれば未検証／不合格とし、通常利用の復元元に選ばない。物理検査と件数だけで業務上の完全性を保証せず、次節のCLI読取り確認も行う。[SQLite公式PRAGMA](https://www.sqlite.org/pragma.html)を参照。

**新規取得時だけ**、SQLと第6節の読取り操作（対象は取得した `$backupPath`）の確認後に、日時・対象DB・取得方法・保存先・版・確認結果をDBと対応する別ファイルへ記録する。次の`userVersion`は表示結果を確認してから記入する。再検査で取得時の `.info.json` を作り直さない。SQLのログにはプレイヤー等の情報が含まれる場合があるのでDBと同様に保管する。

```powershell
[pscustomobject]@{
    createdAt = (Get-Date).ToString('o')
    sourceDb = $dbPath
    backupDb = $backupPath
    method = $backupMethod
    userVersion = 1  # 実際の確認値。未確認のまま記録しない
    validation = 'SQLとアプリの読取り確認に合格'  # 両方を確認した後だけ記録する
    sha256 = (Get-FileHash -LiteralPath $backupPath -Algorithm SHA256).Hash
} | ConvertTo-Json | Out-File -LiteralPath ($backupPath + '.info.json') -Encoding utf8 -NoClobber
Get-Item -LiteralPath $backupPath | Select-Object FullName, Length, LastWriteTime
```

### 6. バックアップを別パスへ復元し、記録を確認する

1. 第3節と同じくWeb本体・CLI・DBツールを停止し、保存処理と全接続の終了を確認する。
2. 現在のDBと`-wal`・`-shm`・`-journal`を削除・置換せず、元の場所で保持する。DBが残る場合は第4節の`Copy-StoppedDbSet`で一式を新規の日時別ディレクトリへ追加保全する。DBが見つからない場合も残存関連ファイル・設定・利用管理記録を保持し、空DBを作らない。
3. 復元元の`.info.json`・`.checks.txt`で取得日時・対象DB・方法・user_versionを確認する。ハッシュが記録済みなら照合する。情報がない場合は対象・日時をファイル名だけで断定せず、検査した内容と元の記録を照合する。
4. `$backupPath`に復元元の絶対パスを設定する。読取り専用の`PRAGMA quick_check; PRAGMA integrity_check; PRAGMA foreign_key_check; PRAGMA user_version;`と第5節の全SQLで、version 1・既存8テーブル・構造・マスタ・保存データの整合性を確認する（既存ログは上書きしない）。現行版以外、版番号だけ正常で構造等が不正、破損・対象不明なら中止し、変換・初期化・版番号書換えを行わない。
5. 以下のようにバックアップを新しい復元先へコピーする。元DB・元バックアップ・他の復元DBは上書きしない。バックアップ取得後の登録・修正・削除は、この復元結果には反映されない。

現在のDBが存在する場合の追加保全例（`$dbPath`は第2節で確認した現在DBのままにする）。元ファイルは移動・削除しない。

```powershell
$preserveDir = Join-Path $env:USERPROFILE ('HanaawasePreserved\' + (Get-Date -Format 'yyyyMMdd_HHmmss'))
Copy-StoppedDbSet -SourceDb $dbPath -NewDirectory $preserveDir
```

```powershell
$backupPath = 'C:\Users\利用者名\HanaawaseBackups\hanaawase_20261203_120000.db' # 実際の復元元
if (-not (Test-Path -LiteralPath $backupPath -PathType Leaf)) { throw '復元元がありません。' }
$backupSidecars = @('-wal','-shm','-journal') | ForEach-Object { $backupPath + $_ } | Where-Object { Test-Path -LiteralPath $_ }
if (@($backupSidecars).Count -ne 0) { throw '復元元に関連ファイルがあります。一式を保全し、第4節Bから新しいバックアップを作成・検証してください。' }
$recheckDir = Join-Path $env:USERPROFILE ('HanaawasePreserved\checks_' + (Get-Date -Format 'yyyyMMdd_HHmmss_fff'))
New-Item -ItemType Directory -Path $recheckDir -ErrorAction Stop | Out-Null
Write-HanaawaseCheckReport -Database $backupPath -ReportPath (Join-Path $recheckDir 'backup-recheck.txt')
```

ここで第5節の判定表と取得時の記録を照合し、合格を確認してからコピーする。再検査のたびに新しいログの保存先を選ぶ。

```powershell
$restoreDir = Join-Path $env:USERPROFILE ('HanaawaseRestored\' + (Get-Date -Format 'yyyyMMdd_HHmmss'))
if (Test-Path -LiteralPath $restoreDir) { throw '復元先は未使用のディレクトリにしてください。' }
[System.IO.Directory]::CreateDirectory($restoreDir) | Out-Null
$restoredDb = Join-Path $restoreDir 'hanaawase.db'
[System.IO.File]::Copy($backupPath, $restoredDb, $false)
$copyTime = (Get-Date).ToString('o')
if ((Get-FileHash -LiteralPath $backupPath).Hash -ne (Get-FileHash -LiteralPath $restoredDb).Hash) { throw '復元コピーのハッシュが一致しません。' }
Get-Item -LiteralPath $restoredDb | Select-Object FullName, Length, LastWriteTime
Write-HanaawaseCheckReport -Database $restoredDb -ReportPath (Join-Path $recheckDir 'restore-checks.txt')
```

元バックアップの隣にWAL・journalが残る場合は、検証済みの単独バックアップとはみなさない。全接続を停止して一式を保全し、第4節Bから新しい出力を作成・検証する。復元先に元DBの古いWAL・journalを持ち込まない。利用管理記録の原本・保全物・過去のバックアップも保持する。

6. 復元先もversion 1・既存8テーブルと第5節の全検証に合格することを確認する。対象を`$restoredDb`へ替え、元ログを上書きしない。元バックアップとコピーのハッシュ一致を確認し、非対応・構造不正・破損なら保全して停止する。DB変換、元DB／バックアップへのSQL適用、空DB作成や版番号書換えによる回避は行わない。
7. Phase1ではプロジェクト直下から復元DBを明示指定し、下記の読取り操作で確認する。試合ID・回戦番号・人物IDは復元DBの一覧から実在するものを選び、必要な全試合・回戦・人物について確認する。読み出し時の再計算照合も利用する。`resume`は保存済みデータの読取りであり、未保存入力を復元しない。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action players all
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action games
# 以下の1は例。一覧に存在するID・回戦番号へ変更して実行する
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action game 1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action round 1 1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action summary 1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action stats 1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\run.ps1 -Database $restoredDb -Action resume 1
```

各コマンドの終了コード0と出力を確認する。現在名・固定名、試合履歴・確定回戦数、取り札・個人別得点・成立役／加算対象、累計・同点順位・平均・役履歴を元の記録と照合する。進行中試合は`game`／`resume`で状態・最小未登録番号・所属履歴を確認し、その番号・3人の担当者を再指定して入力を続けられることを確認する。試験的な`round-save`等は専用の検証コピーだけで行い、確認のために本番へ架空の結果を登録しない。

8. Phase2で復元先を使う場合は第6.1節の「復元先の正式登録」を実行する。復旧後に利用するDBは通常起動時のS00で確認する。

#### 6.1 Phase2の復旧専用コマンド

Web本体、CLI、外部のDBツールを終了し、第3節の手順で停止を確認する。配布時と同じユーザー・Javaの `user.home` で実行する。以下はプロジェクトルートでビルド済みJARを使うPowerShell例。`$dbPath` は元の失敗対象の絶対パスを指定する。起動不能になった時点のS00表示、設定、起動ログと照合する。

**復旧前の保全。** DB一式を第6節の手順で退避し、管理記録とログも元と異なる未使用ディレクトリへコピーする。下例の `$javaHomeDir` は第2節で確認したJavaの利用者ホームに合わせる。管理記録が欠落している場合も、残った完了記録（`.done`）、`.previous`、`.intent`、`.pending` 等をファイル名のまま保存する。破損した原本や失敗時の一時DBとその副ファイルも保持する。管理記録の編集、古い記録の書戻し、ロックファイルの削除は行わない。

```powershell
$jar = (Resolve-Path '.\target\hanaawase-1.0.0.jar').ProviderPath
$javaHomeDir = 'C:\Users\利用者名'  # Javaの user.home に置き換える
$configDir = Join-Path $javaHomeDir '.hanaawase\config'
$evidenceDir = Join-Path $env:USERPROFILE ('HanaawaseEvidence\' + (Get-Date -Format 'yyyyMMdd_HHmmss'))
if (Test-Path -LiteralPath $evidenceDir) { throw '未使用の保全先を選んでください。' }
[IO.Directory]::CreateDirectory($evidenceDir) | Out-Null
Get-ChildItem -LiteralPath $configDir -File -Filter 'database-state.json*' -Force -ErrorAction Stop |
    ForEach-Object { [IO.File]::Copy($_.FullName, (Join-Path $evidenceDir $_.Name), $false) }
```

**未公開の初期化再試行。** S00または保存した利用管理記録で、停止した新規作成の対象と処理番号を確認する。そのUUIDを `$failedId` に設定する。既に正式DBがあるときは次の管理記録修復を検討する。コマンドは過去利用の有無、一時DBの由来とユーザーデータ不在を検査し、保全後に新しい処理番号で初期化する。由来・未公開性・保存データの有無が判断できないときは停止する。

```powershell
$failedId = '元の失敗処理のUUID'
java -jar $jar --hanaawase.recovery-action=retry-initialization "--hanaawase.database-path=$dbPath" "--hanaawase.recovery-operation-id=$failedId"
if ($LASTEXITCODE -ne 0) { throw '初期化再試行が停止しました。表示と保全資料を確認してください。' }
```

**同じ正式DBの管理記録修復。** 公開済みのDBが検証可能であり、管理記録に失敗・中断が残る場合に実行する。全検証に合格した正式DBをそのまま利用する。元の処理番号がある場合は必須。原本欠落・破損で直近の正常利用後に失敗IDが作成されていない場合に限り、保全した管理記録または直近の完了記録と、ディスクに残る保存証跡が一致することを条件にIDを省略できる。履歴が確定できない場合は資料を保全して停止する。

```powershell
$repairArgs = @('--hanaawase.recovery-action=repair-registry', "--hanaawase.database-path=$dbPath",
                "--hanaawase.recovery-evidence-path=$evidenceDir")
# 元の失敗処理番号があるときだけ、記録どおりのUUIDを追加する
if ($failedId) { $repairArgs += "--hanaawase.recovery-operation-id=$failedId" }
java -jar $jar @repairArgs
if ($LASTEXITCODE -ne 0) { throw '管理記録修復が停止しました。保全資料を保持してください。' }
```

**復元先の正式登録。** 第6節で確認した復元コピーについて、コピー元・先・実際のコピー日時・照合したSHA-256を保全資料の `restore.json` に記録する。以下はコピー後の記録例。バックアップの隣には第5節で保存した `.info.json` と `.checks.txt` を保持する。新しい検査結果で古い取得記録を作り直さない。

```powershell
[pscustomobject]@{
    sourceDb = $dbPath
    restoredDb = $restoredDb
    backupDb = $backupPath
    restoredAt = $copyTime
    sha256 = (Get-FileHash -LiteralPath $restoredDb -Algorithm SHA256).Hash
} | ConvertTo-Json | Out-File -LiteralPath (Join-Path $evidenceDir 'restore.json') -Encoding utf8 -NoClobber

$registerArgs = @('--hanaawase.recovery-action=repair-registry', "--hanaawase.recovery-source-path=$dbPath",
                  "--hanaawase.database-path=$restoredDb", "--hanaawase.recovery-backup-path=$backupPath",
                  "--hanaawase.recovery-evidence-path=$evidenceDir")
if ($failedId) { $registerArgs += "--hanaawase.recovery-operation-id=$failedId" }
java -jar $jar @registerArgs
if ($LASTEXITCODE -ne 0) { throw '復元先を正式登録できませんでした。DB・取得記録・保全資料を保持してください。' }
```

`recovery-source-path` の指定が別パスへの切替えの明示になる。元の処理番号がある場合は `$failedId` にそのUUIDを設定する。正常利用後に元DBが不在・破損等で、通常起動が処理番号発行前に停止した場合には、`$failedId = $null` とし、直前の正常な管理記録原本の保全コピーを用意する。コマンドは元DBの異常を再検証する。正常利用時の成功IDを失敗IDに転用したり、誤IDを省略して再実行したりしない。

**結果確認と通常起動。** 終了コード0で表示された復旧処理IDと正式対象DBを控える。同じ条件・資料で再実行すると完了済みの結果を確認できる。別の利用先や新しい失敗がある場合は、以前の要求を再使用できない。終了コード2は引数、3はロック競合、1は照合・検証・保存等の停止を示す。異常時は同じ出力を上書きせず、原因と保全資料を確認する。

専用コマンドのプロセス終了を確認する。通常設定・ショートカットに復旧引数や新規作成指定を残さず、表示された正式DBで通常起動する。

```powershell
$registeredDb = $restoredDb  # 初期化再試行・同じDBの記録修復の場合は $dbPath
java -jar $jar "--hanaawase.database-path=$registeredDb"
```

S00の「利用準備完了」と対象パスを確認する。保存内容は第6節の既存CLIで再照合し、最小未登録番号・担当者3人を確認する。同じDBのCLI更新はWeb本体終了後に行う。バックアップ取得後の登録・修正・削除は復元結果に含まれない。Web業務画面の提供範囲は[最新状態](phase2-current-status.md)を参照する。

### 7. 取得時期と保管場所

1試合の終了後、重要な試合記録の保存後、アプリのバージョンアップ前、DBの移動前、DBの直接操作前、PCの買い替え・初期化前に、日時付きの手動バックアップを取得する。

同じPC内だけではPC・ストレージ故障で元DBとバックアップを同時に失う可能性がある。検証済みDBと対応するメタ情報・検査ログ、別途保管した設定・利用管理記録をUSBメモリ・外付けストレージ等にも複製する。コピー後にSHA-256一致を確認し、媒体を安全に取り外す。以下は用意したUSB内フォルダーへの例で、同名ファイルがあれば上書きせず停止する。

```powershell
$mediaDir = 'E:\HanaawaseBackups'  # 接続した記憶媒体の実際のパス
if (-not (Test-Path -LiteralPath $mediaDir -PathType Container)) { throw '媒体・保存先を確認してください。' }
$mediaDb = Join-Path $mediaDir ([System.IO.Path]::GetFileName($backupPath))
[System.IO.File]::Copy($backupPath, $mediaDb, $false)
if ((Get-FileHash -LiteralPath $backupPath).Hash -ne (Get-FileHash -LiteralPath $mediaDb).Hash) { throw '媒体側のコピーが一致しません。' }
```

DBにはプレイヤー名・試合履歴等が含まれる。DB・設定・ログを公開GitHubリポジトリ等へ不用意にアップロードしない。ソースコード、配布アプリ・画像、記録DBのバックアップを区別し、DBの保全にGitのpushだけで済ませない。これらはすべてローカル媒体で実施でき、自動バックアップ機能は今回追加しない。

## 依存関係とビルド

[build.ps1](build.ps1) はPhase1のコンソール版をコンパイルする。`-Verify` を付けるとPhase1単独の得点計算・STEP4・STEP5の検証を実行する。
[run.ps1](run.ps1) はビルドしてからコンソールを起動する。Phase2のWeb版は [pom.xml](pom.xml) を使ってMavenでビルド・テストする。配布版、ブラウザ、Phase1単独、Nodeを含む全回帰には [共通検証手順](ci-setup.md) の `All` を使う。

[dependencies.ps1](dependencies.ps1)で以下を固定し、SHA-256を照合する。ユーザーのMavenキャッシュにあれば再利用し、なければMaven CentralからGit管理外のbuild/depsへ取得する。

- SQLite JDBC 3.50.3.0、SLF4J API 1.7.36。
- Jackson Core・Databind 2.21.4、Annotations 2.21。

SQLite接続は[SQLite JDBC公式のJDBC使用方法](https://github.com/xerial/sqlite-jdbc)に従う。
JSON入力は[Jackson公式の重複キー検出機能](https://github.com/FasterXML/jackson-core/wiki/JsonParser-Features)を有効にし、数値文字列や小数をIDへ自動変換しない。
Phase1単独の検証ではJUnitを使わず、Javaの検証用クラスを明示的に起動し、失敗時は非0で終了する。Phase2のMavenテストではJUnitを使用する。
