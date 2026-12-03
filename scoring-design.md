# STEP 3 得点計算ロジックの設計・実装

2026-11-30。対象は[機能仕様](phase1-functional-spec.md)F-03・F-05～F-09のうち、メモリ上で行えるマスタ検証・入力検証・札点・役判定・役点・回戦得点計算。
計算コアはJava 21の標準ライブラリだけで実装し、画面・DB・外部依存ライブラリを使用しない。STEP 5では外側に[JSON・SQLiteアダプター](phase1-guide.md)を追加した。

## クラスの責務

| クラス | 責務 |
|---|---|
| [Card / CardType](src/main/java/jp/hanaawase/scoring/Card.java) | 札のID・月・名前・種別・点・画像パスと、種別ごとの札点 |
| [CardMaster](src/main/java/jp/hanaawase/scoring/CardMaster.java) | 48枚・264点・各種枚数・固定IDと月／種別／画像パスの対応を検証。未知ID・重複札を拒否 |
| [CsvCardMasterReader](src/main/java/jp/hanaawase/io/CsvCardMasterReader.java) | 既存の6列UTF-8札マスタCSVを読み込むI/Oアダプター |
| [CardPointCalculator](src/main/java/jp/hanaawase/scoring/CardPointCalculator.java) | 1人の取り札の札点を合計。0枚は0点 |
| [Yaku](src/main/java/jp/hanaawase/scoring/Yaku.java) | F-07の16役のコード・表示名・所定役点・成立条件 |
| [YakuDetector](src/main/java/jp/hanaawase/scoring/YakuDetector.java) | 1人の取り札に対し全役を判定。必要枚数以上で成立、同一役は1回 |
| [YakuPointCalculator](src/main/java/jp/hanaawase/scoring/YakuPointCalculator.java) | 4つの重複例外を適用し、加算対象の役点を合計 |
| [YakuResult](src/main/java/jp/hanaawase/scoring/YakuResult.java) | 成立役と加算対象フラグ。加算対象外の成立役も残す |
| [ScoreModels](src/main/java/jp/hanaawase/scoring/ScoreModels.java) | 入力・所属枠のスナップショット・計算結果を表す不変の値 |
| [RoundCalculator](src/main/java/jp/hanaawase/scoring/RoundCalculator.java) | 入力全体を検証してから3人の得点を計算し、枠順の結果と最高得点者を返す |

計算処理はファイル読込や出力を行わない。CSV読込は呼出側で実行する。
既存CSVは引用符を使わない6列形式であり、この読込器は引用符・列数の不一致を拒否する。汎用CSV編集ツールの仕様は対象外。
マスタ上の画像パスは検証するが、画像ファイルは開かない。

## データの流れ

```text
既存CSV → CsvCardMasterReader → 検証済みCardMaster
                                         ↓
RoundInput + RoundContext → RoundCalculatorの入力検証
                                         ↓
                      札点計算 + 16役判定 → 4例外適用 → 役点合計
                                         ↓
                 自分の札点 − 88 + 自分の役点×2 − 他2人の役点
                                         ↓
                 札点総和264・得点総和0を検算 → RoundResult
```

入力が異なる3人・3枠か、登録済みの人物か、札ID1～48が重複・不足なくそろうかを計算前に検証する。
1人の役判定・札点計算では48枚未満の部分集合を許可するが、同一人物内の重複は拒否する。
入力エラーはIllegalArgumentException、計算後の総和不一致はIllegalStateException、CSVの読込失敗はIOExceptionで呼出側に返す。
結果・入力コレクションはコピーして保持し、入力順や呼出回数に左右されない。

RoundContextは試合ID・予定回戦数（3/6/9/12）・playerIdからseatNoへの対応を呼出側から受け取る。
同じ枠の歴代参加者が複数登録されていても、その回戦で担当するのは1人に限定する。
コンテキストが正しい登録情報であることの取得・照合はSTEP 5の担当であり、このクラスはDBへ問い合わせない。

## Javaからの呼出例

```java
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.scoring.RoundCalculator;
import jp.hanaawase.scoring.ScoreModels.*;

var master = CsvCardMasterReader.read(Path.of("hanafuda_cards.csv"));
var context = new RoundContext(100L, 12, Map.of(17L, 1, 18L, 2, 19L, 3));
var input = new RoundInput(100L, 1, List.of(
    new PlayerCards(17L, IntStream.rangeClosed(1, 16).boxed().toList()),
    new PlayerCards(18L, IntStream.rangeClosed(17, 32).boxed().toList()),
    new PlayerCards(19L, IntStream.rangeClosed(33, 48).boxed().toList())
));
var result = new RoundCalculator(master).calculate(input, context);
// result.results(): 枠順に回戦得点140、-135、-5。合計0。
// result.highestScorers(): playerId=17、seatNo=1。
```

PlayerScoreから札枚数・札点・成立役・加算役・役点・回戦得点を参照できる。
highestScorersは当該回戦の最高得点者全員であり、確定済み試合状態に基づく「次回戦の有無」の判断は行わない。
各回戦の親枠は最初からA→B→C→A→…の順で固定されている。回戦番号`r`に対応する固定枠を`seatNo = ((r - 1) % 3) + 1`で参照する（1=A、2=B、3=C）。第1・4・7・10回戦はA、第2・5・8・11回戦はB、第3・6・9・12回戦はC。`highestScorers`は最高得点者の情報として維持し、親の決定には使用しない。入力対象の回戦を選択する処理は親枠の割当てから独立し、未登録状況によって各回戦の親枠を変更しない。その回戦の親枠の確認済み担当者が親を務める。代打・復帰で順序は変わらず、担当者確認前の人物は候補とする。全予定回戦確定時は次回戦なし。親はDBへ保存しない。

2026-12-03実装：共通処理は`jp.hanaawase.rules.DealerRotation.seatNo(int roundNo)`。正の回戦番号を受け取り、その回戦の固定された親枠を返す。0以下は拒否する。予定回戦数の範囲検証は既存の試合・回戦処理が行う。`Game.nextDealer()`は選択された入力対象回戦の固定枠だけを返し、`RoundView.dealer()`は回戦の実担当者から人物を返す。共通処理はJava標準以外に依存せずPhase2から直接利用可能。CLI契約は[使い方](phase1-guide.md#親情報のjson出力)、今回の検証結果は[STEP 5追記](step5-test-results.md)を参照。

## ビルドと実装確認

JDK 21がPATHにあるWindowsのPowerShellで実行する。Maven・Gradleは不要。現在のビルドはSTEP 5のJSON・SQLite用依存関係も解決する。

```powershell
.\build.ps1
.\build.ps1 -Verify
```

実行ポリシーでスクリプトを起動できない環境では、管理方針に従い、必要に応じて次のように当該プロセスだけに適用する。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -Verify
```

出力先はbuild/classesとbuild/test-classesで、Git管理対象外。
コンパイルはUTF-8・Java 21指定で、全警告をエラー扱いにして実行する。

2026-11-30に以下の実装確認が成功した。

- [固定期待値](samples/manifest.json)に対する41件の役判定・札点・役点の一致。
- 正常回戦4件の全員の内訳・得点・最高得点者・順序非依存・再現性の一致。
- 型付き入力として表現できる不正回戦8件の拒否（札重複、札不足、未知札、人物重複、未登録人物、人数不足、回戦範囲外）。
- 異なる試合ID・同一枠・単体計算の不正ID／重複・役一覧重複・不完全／重複マスタの拒否、入力のコピー、代打の所属枠による計算の9件。

検証は[ScoringVerification](src/test/java/jp/hanaawase/scoring/ScoringVerification.java)で行う。JUnitはまだ導入していない。
build.ps1はテスト用にJSONの固定期待値をTSVへ移し、Java側が実際の計算結果と比較する。期待値をJavaの計算ロジックから生成しない。
この変換は開発用の橋渡しで、アプリのJSON読込機能ではない。
文字列の札ID・必須項目欠落・JSON構文エラー・重複JSONキーの4例は、STEP 5でJSON入力アダプターを実装し、拒否できることを確認済み。

## 後続の作業

STEP 4の計算テストは完了。既存62件と追加7,778件の結果と受け入れ条件への対応は[STEP 4テスト報告](step4-test-results.md)を参照。build.ps1 -Verifyは追加テストも実行する。
JSON読込・型検証・重複JSONキー検出、確定回戦の二重登録・最小欠番・試合状態・有効プレイヤーの候補制御、保存直前の再確認は[STEP 5](phase1-guide.md)で実装済み。
回戦管理、累計・順位、修正・削除、履歴再開、個人成績、SQLite保存もSTEP 5で接続・検証済み。
