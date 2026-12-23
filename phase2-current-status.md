# Phase2 最新状態

2026-12-24 JST。**STEP10-Cの手順2のうち、連打防止と次回戦の開始・続行表示を修正し、Windowsで全回帰合格。** STEP10-C全体の受け入れと実戦投入の判断は保留。10-D未着手。

## 再開位置

- [C報告の12月24日追記](phase2-step10-c-results.md)を参照。今回の作業はここまで。次の依頼は手順3の仕様変更案の整理から。利用者が再現報告まで保留した事象の調査、後続機能の実装は行わない。手順1の整理はチャットのみ。
- 修正版は `main b2bdcf3` に対する未コミット差分。[修正版JAR](target/hanaawase-1.0.0.jar) は次のビルドで置換される。実測時の[B候補版](build/phase2-verification/step10-b/20261217-0327/candidate-final/)・[C実機用キット](build/phase2-verification/step10-c/kit/)・PC2用ZIPは更新していない。実測記録の対象版と修正版を区別する。
- [手順書](build/phase2-verification/step10-c/kit/guide.html)・[記録票](build/phase2-verification/step10-c/kit/book.html)・[受領原本](build/phase2-verification/step10-c/results/record-20261223060649506.json)・既存の専用homeと証拠を保全。`-auto1`・`-auto2` は準備確認専用。通信切断・PC再起動・別PCへの転送は本人の許可後に行う。実利用DB・home・既存バックアップへ書き込まない。
- [条件76行](phase2-step10-conditions.csv)・[ケース207行](phase2-step10-cases.csv)・[明細2,716行](phase2-step10-runs.csv) はB反映時のまま。今回の自動試験で実測や最終判定を代替しない。
- 正本は採用ルール、[要件§8](phase2-requirements.md)、[画面設計](phase2-screen-design.md)、[システム設計§13～14](phase2-design.md)、[テストケース](phase2-test-cases.md)。今回承認された表示の変更は設計書改訂時に反映する。

## 直近の照合

[Windows All](build/phase2-verification/runs/20261224-002753-690-All/) は通常1,463件・配布17件、Phase1単独、Node、レポート検査を通過。対象入力は `source.sha256`、JARは `distribution-reports/jar.sha256` を参照。実ブラウザの自動試験にはPlaywrightのChromiumを使用。修正版の実機での手動操作、両OSのCIは未実施。

## 残件と解決条件

| 管理ID | 現在の範囲 | 担当と確認事項 |
|---|---|---|
| P2-V01（P2） | BはWindows 11／NTFSで配布・復旧、停止時非更新を確認。[05-6](phase2-step05-6-results.md)のOS・FS対応制限あり | Cで各実機の環境確認、Dで対象版Ubuntuを照合 |
| P2-V02（P2） | 両ロック、実ACL拒否・復元、専用子JVM異常終了を確認。native close／OS資源の実故障、電源断・機器故障は未検証 | Dで注入範囲と限界を明示。DB競合は設定5,000msに対して実測最大5,727.665ms |
| P2-V03（P2） | B報告時の対象版ActionsはWindows固有9枠・Ubuntu 50枠が実施不能。ローカルのorigin/mainはb2bdcf3、CIの成否は未照合 | Dで対象commitの両OSジョブ・XML・版・artifact、Ubuntuループバック限定を確認。通信切断・別PC・再起動はCの対象版と証拠を区別 |
| P2-V04（P2） | 1,200回戦のS13初回p95はChrome 1,833.9ms、Edge 1,969.9ms。Edgeで1回2,350.8ms | Cで両PCのS13長い履歴・初回表示、画面各状態とD01～05を照合。48画像・実戦・独立手計算は利用者指定の保留範囲を尊重 |
| P2-V05（P3） | BはwinverとCIMでWindows 11 Pro 26H2 26300.10251を確認。レジストリ表記に差。[試験§2](phase2-test-cases.md)を更新 | Cでも実機別のwinverと実版、画面と資源の記録が必要 |
| P2-M02（P3） | C42の旧画像リンク欠落。Bは§6.3～6.4の本文と[ガイド](phase1-guide.md)で復元確認 | 資料整理時に経緯を確認。推測で復元・削除しない |
| P2-M03（P3） | SLF4J NOP、Node SQLite experimental、Mockito agent、ブラウザのログを試験結果と分離 | Dで終了コード・XML・実害を確認 |
