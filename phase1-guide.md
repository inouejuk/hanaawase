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

## コマンド一覧

すべてrun.ps1の`-Action`以降に指定する。登録で返されたIDを使用する。

| Actionと引数 | 内容 |
|---|---|
| init [project-root] | 新規DBへ札マスタ・既存の8テーブルDDLを一括適用 |
| player-add 名前 | プレイヤー登録。前後空白を除去、1～255文字、同名可 |
| players [all] | 通常は有効な候補。allなら無効化済みも含む |
| player-rename 人物ID 名前 | マスタ名を変更。過去の試合の固定名は変更しない |
| player-disable 人物ID | 新規試合・代打の候補から除外。履歴は残す |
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

2回戦以降はJSONのgameId・roundNo・playerId・cardIdsを実際の取り札に合わせて指定する。
12回戦の全番号が保存されるとCOMPLETEDとなり、次回戦と次回戦の親は出力しない。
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
親はA→B→C→A→…の順で回戦番号により固定する。第1・4・7・10回戦はA、第2・5・8・11回戦はB、第3・6・9・12回戦はC。得点・同点にかかわらず、その回戦の親枠の担当者が親を務め、代打・復帰でも順序は変わらない。再開・削除後も最小未登録番号に対応する親枠を使い、担当者確認前の人物は候補として扱う。親そのものはDBへ保存しない。

この親ルールは変更後の仕様であり、CLIの出力を含む既存コードの対応は別途必要となる。

## 依存関係とビルド

[build.ps1](build.ps1)でコンパイル、`-Verify`付きで全テストを実行する。
[run.ps1](run.ps1)はビルドしてからコンソールを起動する。[pom.xml](pom.xml)はIDE等での依存関係解決用。テストの実行入口はbuild.ps1 -Verifyとする。

[dependencies.ps1](dependencies.ps1)で以下を固定し、SHA-256を照合する。ユーザーのMavenキャッシュにあれば再利用し、なければMaven CentralからGit管理外のbuild/depsへ取得する。

- SQLite JDBC 3.50.3.0、SLF4J API 1.7.36。
- Jackson Core・Databind 2.21.4、Annotations 2.21。

SQLite接続は[SQLite JDBC公式のJDBC使用方法](https://github.com/xerial/sqlite-jdbc)に従う。
JSON入力は[Jackson公式の重複キー検出機能](https://github.com/FasterXML/jackson-core/wiki/JsonParser-Features)を有効にし、数値文字列や小数をIDへ自動変換しない。
JUnitは未導入。現在の自動検証はJavaの検証用クラスを明示的に起動し、失敗時には非0で終了する方式。
