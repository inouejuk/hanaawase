# Phase2 最新状態

2026-12-17 JST。**STEP01～09・STEP10-A完了。STEP10-Bは開始可能、未着手。** B以降は利用者の指示待ち。MVPの最終判定は未実施。

## 再開位置

- [STEP10-A報告・照合手順](phase2-step10-a-results.md)を参照。対象は `main d38eb1a`。09-Fの未コミットだった成果はHEADに収録済み。Aは文書とCSVのみ。既存の工程依頼書4本と実施表を含む未追跡ファイルを保全する。
- [条件別判定76行](phase2-step10-conditions.csv) → [ケース207行](phase2-step10-cases.csv) → [明細2,668枠](phase2-step10-runs.csv)。全て未実施。明細は入力・障害・環境等の計画。試験候補は実際のメソッドと対応付ける。過去結果は参考欄のみ。
- Bでは [共通検証](ci-setup.md) のCheck、Git・未追跡・入力・プロセス・ロックの再照合から始める。WindowsとUbuntuの自動・配布・CI、復旧、性能を担当。Cは実機・実物・実戦、Dは修正後の再確認と全条件判定。Bで使用する復旧用JVMも専用homeに統一する。実利用DB・home・バックアップを試験に使わない。
- 正本は採用ルール、[要件§8](phase2-requirements.md)、[画面設計](phase2-screen-design.md)、[システム設計§13～14](phase2-design.md)、[テストケース](phase2-test-cases.md)。S00～S13の接続と過去の確認範囲は[09総括](phase2-step09-results.md)・[09-F](phase2-step09-f-results.md)を参照。

## 直近の照合

12月17日 [Aの照合記録](build/phase2-verification/step10-a/20261217-0118/) と [09-F All](build/phase2-verification/runs/20261216-230425-280-All/) を参照。Check終了0、前回AllはPASS、入力274件一致。現存JARのSHA-256は `98ad53de41ceaffe6a334b61e2160dfaa3b554e343a5137a2044eee162a62927`。Aで再ビルド・全回帰・実機試験・Actionsは実施していない。

## 残件と解決条件

| 管理ID | 現在の範囲 | 担当と確認事項 |
|---|---|---|
| P2-V01（P2） | [05-6](phase2-step05-6-results.md)でWindowsのfsutil・Ubuntu 24.04のunix:nlink、既存DB・排他・安全停止を確認。公開・記録保存にOS/FS制限 | Bで配布先の権限・FS/providerと停止・非更新を再確認。対応拡張は別途承認 |
| P2-V02（P2） | [05-3](phase2-step05-3-results.md)・[05-4](phase2-step05-4-results.md)の注入・共有拒否・子JVM異常終了の範囲。実ACL、native close／OS資源失敗、電源断・機器障害は未検証 | Bで注入と実測を分け、Dで未検証範囲と限界を明記 |
| P2-V03（P2） | 05-6の両OS CI・Windows物理切断・アプリ再起動は基盤版。最終版は未確認 | Bで最終版の両OS Actions URL・artifact・件数とループバック、Cで通信切断・別PC・OS再起動と再開 |
| P2-V04（P2） | 09-FでChrome・EdgeのS00～S13代表140条件を自動確認 | Bで小規模・1,200回戦の性能20値、p95・最大。Cで各画面状態とD01～05、2台、48画像・実物同等候補、実戦と独立手計算 |
| P2-V05（P3） | CIMのWindows 11 ProとregistryのWindows 10 Proが不一致。Chrome・Edge実測版も[試験§2](phase2-test-cases.md)候補と異なる | B測定前・C実機でwinver、CPU/RAM・SSD・物理画面・実版を確定。候補変更時は根拠と改訂を記録 |
| P2-M02（P3） | C42の旧PNGは `bdddb42` で削除、§6.3の画像リンクは欠落。経緯未確認。手順本文あり | Bは§6.3～6.4と[利用ガイド](phase1-guide.md)を使用。資料整理時に旧図・不明生成物の用途と承認を確認。推測で復元・削除しない |
| P2-M03（P3） | SLF4J NOP、Node SQLite experimental、Mockito agent、OS一時領域は既知の注意点 | B・Dで終了コード・XML・実害と区別。不要な依存更新・警告抑止・既存一時物削除を避ける |
