# Phase2 最新状態

2026-12-13（JST）。`main 4e52da8` ＋STEP07-C・08-A差分。**STEP01～07と08-A完了。次は08-B（未着手）。** [08-A成果・受渡し](phase2-step08-a-results.md)・[STEP07全体](phase2-step07-results.md)・[07-Cの受渡し](phase2-step07-c-results.md#8-step08への受渡し)。仕様は[要件](phase2-requirements.md)・[画面設計](phase2-screen-design.md)・[システム設計](phase2-design.md)・[テストケース](phase2-test-cases.md)を参照。

## 到達点と検証

- S00の正式READYからS01で試合を開始し、S02～S05でA/B入力、補集合Cと3人の確認、訂正、D04、S01保留移動まで利用可能。NEW・EDIT各1件、担当者確認待ちNEW、起点凍結・EDIT取消に対応。S02通常の4ボタンは準備中。**S05は未保存。確定・計算ボタンは無効で保存POSTはない。**
- 08-Aは確認済みNEWを同一書込みTX内で再検証し、Phase1の計算・一括保存・個人別検算を行う内部処理を専用DBで検証した。全試合情報の指紋照合、最小未登録番号、枠と実担当者、無効化済み同枠所属者、札ID別照合、欠番・完了判定、競合拒否・rollbackを確認。CLI、得点計算、8テーブルは維持。
- Windowsの `All` は `build/phase2-verification/runs/20261213-115359-569-All/` でPASS。通常1,037件（新規141件含む）、配布9件（Playwright 2件含む）、Phase1単独8,004件、Node 2本とCIレポート検査に合格。最終Checkで入力一致。Ubuntu・リモートActionsは今回未実施。
- [AGENTS.md](AGENTS.md)と[検証環境](ci-setup.md)を参照。切替時はWindowsで `powershell.exe -NoProfile -File .\scripts\verify.ps1 Check`。DB・home・tmpは専用領域を使い、実利用homeを参照する開発起動は使わない。

## 08-Bへの契約

- [08-A第8節](phase2-step08-a-results.md#8-08-bへの受渡し)と設計6・7・9章を参照。正式ReadinessGuard、CSRF、操作セッション、DRAFT専用SAVE_NEWトークン、RoundDraftService.updateDatabaseを使用。D04・C確認用トークンを流用しない。直近同一再送を共通制御で先に判定し、初回は所有・bootId・generation・draftId・対象・revision・モード・段階・状態を照合する。
- 共通ロック下で受付により改訂が進む前の最新NEWを特定し、JdbcUpdateTransactionのworkから `NewRoundSave.save(connection, admittedDraft)` を呼ぶ。表示値・古いViewを使わない。返るSummaryはTX内の検算済み値で、まだCOMMIT前。例外理由の案内と共通のDB終了状態を区別する。
- COMMIT観測→接続終了→操作結果記録→保存対象解放・反映→公開→ロック解放を維持。rollback確認時は入力・旧基準保持、UNKNOWN・反映失敗は全更新停止。08-CでS06結果表示・統合検証、STEP09で次回戦・再開・履歴・成績・代打・正式EDIT・修正削除・起点NEWのnextBaseSnapshotとS10復帰を結合する。STEP10で実物・実戦を含む全76条件の最終判定を行う。

## 残る検証と環境制限

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、05-3結果 A§3/B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | 05-3結果 B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・S01～S05表示確認済み／後続範囲未検証 | S01～S05、担当確認・EDIT取消、A変更のD04はChrome・Edgeで4画面幅と200%表示を確認。実物の同等札照合は未実施 | 08～10 | 後続の業務画面と最終版でモバイル・2台PC・実物札・実戦・手計算を検証する。画像48枚と同等札候補、性能20値・p95・最大値は設計13に従う | [07-C成果](phase2-step07-c-results.md)、[07-B成果](phase2-step07-b-results.md)、[07-A成果](phase2-step07-a-results.md)、[STEP06成果](phase2-step06-results.md)、05-1結果 §8/10、テスト第2/5章・P2-C31～39/70～72 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | 05-1結果 §3/10、05-2結果 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | 05-2結果 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | 05-2結果 A-9/E-3/E-8、05-4結果 A-5、AGENTS.md |
