# STEP10-D 実機キットの再生成

対象は 20261224-0645 版の検証手段だけ。候補 JAR、JDK、人工 DB、札画像、空の記録票のデータをそのまま引き継ぐ。[障害・検証結果](../phase2-step10-d-results.md#7-pc2の実機キット修正) を参照。

## 入力

- Git の本ディレクトリと `img/cards`、PC1 に保存した旧 D の `build/phase2-verification/step10-d/20261224-0645/packet/kit` を使う。別の場所にある場合だけ `prepare.ps1` に `-SourceKit '展開済みの旧Dのkit絶対パス'` を渡す。生成した新版を次回の入力にはしない。
- 旧 D の `files.csv` の SHA-256 は `699e453e6df8470c95e1681ebedf013fdfa6c218d989d026801d920b34d09644`。生成前にこの値、全553件、JAR 固有の SHA-256 を検査する。旧 CLI もファイルとして照合するだけで起動も再配布もしない。欠落・不一致時は停止して原本を確認する。C 版や別の JAR は使えない。
- 旧 D の手順書と白紙票を固定入力として、識別子・照合件数・手順を更新する。試験結果や記入済み JSON、既存の home は取り込まない。全生成物は Git 除外の `build/` 内に置く。

## Windows PowerShell での実行

プロジェクト直下で他の検証が終了したことを確認し、1行ずつ直列で行う。以下の例は未使用の日時を採番する。既存の packet を再利用・上書きしない。エラー時は先に進まない。

```powershell
$id = Get-Date -Format yyyyMMdd-HHmm
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\phase2-step10-d\prepare.ps1 -RunId $id
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\phase2-step10-d\test.ps1 -RunId $id
$packet = ".\build\phase2-verification\step10-d\$id\packet"
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "$packet\kit\field.ps1" Check PC1
Get-FileHash -Algorithm SHA256 "$packet\step10-d-$id-windows.zip"
```

- 生成時は同梱 JDK で `FieldDatabase.java` をコンパイルし、JAR 内の sqlite-jdbc と jackson-core だけを検証用クラスパスへ取り出す。検証用のクラスをアプリや Maven の入力に含めない。新規コピーで3種の人工 DB と行数を検査する。
- `test.ps1` は ZIP の CRC、論理データ全列・型・順序、異常 DB、改変検出を試す。異常データの作成は新しい検証用コピーのみ。実機手順は生成された `kit/guide.html` に従う。起動から終了までを確認した版だけを転送対象とする。
- ZIP は `files.csv` を含むキットのみ。別 PC では展開前に配布元が記録した SHA-256 を照合し、空のローカル作業場所へ展開する。配布元のハッシュと突合しないまま ZIP 内のスクリプトを信頼しない。出所情報や端末の制御により拒否された場合は設定を変更せず、対象・時刻・エラーを保存する。
- 一覧末尾の行は生成済み `field.ps1` のハッシュ。その他の行は UTF-8・LF 区切りのハッシュをスクリプトに固定し、一覧の削除・差し替えも検出する。DB の検査対象は停止・排他読取り・副ファイル確認・ハッシュ照合後の `snapshot.db`。同じバイト列をメモリにも取り込んで整合性を再検査するため、DB サイズに応じた空きメモリが必要。失敗時は採取完了と扱わない。
