# Phase2 最新状態

2026年12月17日（JST）。**STEP01～09完了。STEP10は未着手。** [STEP09総括・全76条件](phase2-step09-results.md)と[09-F画面統合・8シナリオ](phase2-step09-f-results.md)を参照。仕様の正本は[要件](phase2-requirements.md)・[画面設計](phase2-screen-design.md)・[システム設計](phase2-design.md)・[テストケース](phase2-test-cases.md)。

## 到達点と検証

- S00～S13を接続済み。S01と試合の担当者名から、登録番号単位の出場・得点・平均・役履歴へ進める。試合は枠別、個人は実担当者別。未出場は平均未算出、0枚での出場も1回に数える。修正・削除後は保存済みデータを再取得する。
- 12月16日23:04～23:58の [Windows All](build/phase2-verification/runs/20261216-230425-280-All/) はPASS。通常1,416件、配布15件（Chromium 8件を含む）、両CIレポート検査、Phase1単独8,004件、Nodeデータ・スキーマ検証に合格。12月17日に同じJARで [Chrome・Edgeの140条件](build/phase2-verification/step09-f/display-20261217-002139/) を確認した。終了後Checkで検証入力一致、実利用DBハッシュ一致、検証用プロセス・ロック解放を確認。
- 検証対象は `main 5a8c68e` と09-Fの未コミット差分。新規 `PlayerHistory.java`、`player-stats.html`、`PlayerHistoryTest.java`、`PersonalStatsMvcTest.java`、成果報告書2本を含む。仮画面 `upcoming.html` は削除。コミット・pushはしていない。作業引継ぎ時は未追跡を含めて保全し、[共通検証](ci-setup.md)のCheckと対象回の `source.sha256` で照合する。

## STEP10への申し送り

- 利用者の指示後に着手する。[総括第3節・第8節](phase2-step09-results.md)に従って最終版の全76条件を判定する。09-Fでの自動試験・代表画面の確認はSTEP10での最終受け入れを兼ねない。
- 確定済み履歴と未保存入力を分離し、同一TXでの更新後基準取得、COMMIT観測・接続終了・結果記録後の反映、結果不明時の再送禁止を維持する。操作照会から更新しない。再起動後はS01・S09・S10・S13で現在値を確認し、欠番再開は明示POSTと3人確認を経る。実利用データに試験用の更新を行わない。

## 残る検証と環境制限

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、05-3結果 A§3/B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | 05-3結果 B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・S00～S13代表状態確認済み | 同じ配布JARでChrome・Edge各4画面幅と200%を確認。全状態の実機操作・実物札は未確認 | 10 | 最終版で全画面とD01～05、2台PC、実物・実戦・手計算、画像48枚と同等札候補、性能20値・p95・最大値を確認。モバイル実機はMVP対象外 | [09-F成果](phase2-step09-f-results.md)、[総括第8節](phase2-step09-results.md)、試験P2-C31～39/70～72 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | 05-1結果 §3/10、05-2結果 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | 05-2結果 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | 05-2結果 A-9/E-3/E-8、05-4結果 A-5、AGENTS.md |
