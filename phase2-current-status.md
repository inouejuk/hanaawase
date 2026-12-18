# Phase2 最新状態

2026-12-18 JST。**STEP10-C準備完了・実測待ち。** STEP01～09、10-A、10-BのWindowsローカル検証は完了。10-Dは未着手。実戦投入・MVP最終判定は保留。

## 再開位置

- 利用者は [実機手順書 第1節](build/phase2-verification/step10-c/kit/guide.html#ready) の Check PC1 と [記録票](build/phase2-verification/step10-c/kit/book.html) の保存確認から開始。通信切断・PC再起動・別PCへの転送は本人の許可後に行う。実戦の手計算は入力前に固定する。
- 次のCodexは [C報告](phase2-step10-c-results.md) と [工程指示](phase2-step10-c-codex.md) を確認し、届いた記録と [専用の証拠](build/phase2-verification/step10-c/results/) を照合する。`-auto1`・`-auto2` は準備確認専用。実測待ちの監視・再生成は不要。受領分だけ [Aの照合手順](phase2-step10-a-results.md) に従い共通表へ反映し、差異・未実施・再試験を区別する。実利用DB・home・既存バックアップへ書き込まない。
- 開始時は `main 3bdfbae`、作業ツリーはクリーン。[B報告](phase2-step10-b-results.md) 当時の差分は取り込み済み。Cの変更は準備用ファイル・報告書・本索引。キットと [PC2用ZIP](build/phase2-verification/step10-c/step10-c-windows.zip) はGit対象外。PC2へは未転送。
- [C用JAR](build/phase2-verification/step10-b/20261217-0327/candidate-final/hanaawase-1.0.0.jar) のSHA-256は `7a3a9ec79516f6cc3de1c77689928069f9b6e37ec6e3ff0c0a44c35a50f5411b`。同じ場所に版・差分・`source.sha256`・画像一覧を保全。初回の `candidate/` はS13修正前。実機へ渡す前にハッシュを照合する。
- [条件76行](phase2-step10-conditions.csv)・[ケース207行](phase2-step10-cases.csv)・[明細2,716行](phase2-step10-runs.csv) にBの結果を反映。初期B 2,089枠にS13の8枠を追加。再試験を反映すると合格2,038・実施不能59。性能の初回40枠も保存。Cの579枠とDの76条件は未実施。
- 正本は採用ルール、[要件§8](phase2-requirements.md)、[画面設計](phase2-screen-design.md)、[システム設計§13～14](phase2-design.md)、[テストケース](phase2-test-cases.md)。S00～S13の接続と過去の確認範囲は[09総括](phase2-step09-results.md)・[09-F](phase2-step09-f-results.md)を参照。

## 直近の照合

[C準備の証拠](build/phase2-verification/step10-c/20261218-1226/) に共通Check、B版入力274件、実行JAR・画像48枚、試験DB3種類、Chrome・Edgeヘッドレスでの記録票の確認、Q保存・アプリ再起動後の第2回戦親Bと3人確認、停止・採取の記録を保全。実際の通信切断・OS再起動・別PC・実物札・手計算・実戦の判定は残っている。[修正後All](build/phase2-verification/runs/20261218-080617-207-All/) はBの結果。Cで再ビルド・全回帰は行っていない。

## 残件と解決条件

| 管理ID | 現在の範囲 | 担当と確認事項 |
|---|---|---|
| P2-V01（P2） | BはWindows 11／NTFSで配布・復旧、停止時非更新を確認。[05-6](phase2-step05-6-results.md)のOS・FS対応制限あり | Cで各実機の環境確認、Dで対象版Ubuntuを照合 |
| P2-V02（P2） | 両ロック、実ACL拒否・復元、専用子JVM異常終了を確認。native close／OS資源の実故障、電源断・機器故障は未検証 | Dで注入範囲と限界を明示。DB競合は設定5,000msに対して実測最大5,727.665ms |
| P2-V03（P2） | B報告時の対象版ActionsはWindows固有9枠・Ubuntu 50枠が実施不能。現在のローカルorigin/mainは3bdfbae、CIの成否は未照合 | Dで対象commitの両OSジョブ・XML・版・artifact、Ubuntuループバック限定を確認。Cで通信切断・別PC・OS再起動 |
| P2-V04（P2） | 1,200回戦のS13初回p95はChrome 1,833.9ms、Edge 1,969.9ms。Edgeで1回2,350.8ms | Cで両PCのS13長い履歴・初回表示、画面各状態とD01～05、48画像、実戦・独立手計算を確認 |
| P2-V05（P3） | BはwinverとCIMでWindows 11 Pro 26H2 26300.10251を確認。レジストリ表記に差。[試験§2](phase2-test-cases.md)を更新 | Cでも実機別のwinverと実版、画面と資源の記録が必要 |
| P2-M02（P3） | C42の旧画像リンク欠落。Bは§6.3～6.4の本文と[ガイド](phase1-guide.md)で復元確認 | 資料整理時に経緯を確認。推測で復元・削除しない |
| P2-M03（P3） | SLF4J NOP、Node SQLite experimental、Mockito agent、ブラウザのログを試験結果と分離 | Dで終了コード・XML・実害を確認 |
