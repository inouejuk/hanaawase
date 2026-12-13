# Phase2 最新状態

2026-12-13（JST）。`main f496cde` ＋STEP08-B差分。**STEP01～07、08-A・08-B完了。次は08-C（未着手）。** [08-B成果と受渡し](phase2-step08-b-results.md)・[08-Aの保存処理](phase2-step08-a-results.md)・[07-Cの確認状態](phase2-step07-c-results.md#8-step08への受渡し)。仕様は[要件](phase2-requirements.md)・[画面設計](phase2-screen-design.md)・[システム設計](phase2-design.md)・[テストケース](phase2-test-cases.md)を参照。

## 到達点と検証

- 正式READYからS01で試合開始、S02～S05で取り札入力・訂正・担当確認・D04とC確認が可能。NEW・EDIT各1枠、起点凍結・EDIT取消に対応。**通常のS05は未保存で確定・計算ボタンは無効。** S02の通常4ボタンは準備中。
- NEW専用の保存POSTを共通制御と08-Aの同一TX保存へ接続。直近同一再送、結果記録、保存対象解放、rollback時の入力保持、UNKNOWN・反映失敗時の更新停止、手動照会を確認。結果GETは番号と担当者別得点の最小表示。通常画面からの保存・正式S06は未実装。
- Windowsの最終Allは `build/phase2-verification/runs/20261213-160604-619-All/` でPASS。通常1,067件、配布10件（Chromium 3件含む）、CIレポート検査、Phase1単独8,004件、Node 2本合格。最終Checkで入力一致。保存は専用DB・MockMvcとChromium用fixtureで検証。Ubuntu・リモートActionsは今回未実施。
- 切替時は[AGENTS.md](AGENTS.md)と[共通検証環境](ci-setup.md)に従い、Windowsで `powershell.exe -NoProfile -File .\scripts\verify.ps1 Check`。DB・home・tmpは専用領域を使い、実利用homeを参照する開発起動は使わない。

## 08-Cへの契約

- [08-B第8節](phase2-step08-b-results.md#8-08-cへの受渡し)参照。S05に表示する現在のNEWと同じ版のDRAFTフォームで、正式ReadinessGuard内から `RoundCommitService.issue` を呼ぶ。専用SAVE_NEWと照会IDを使い、CSRF付き `POST /drafts/{id}/commit` を結合する。C確認トークン・画面上の札や得点・任意の戻り先は送らない。
- 303先の `GET /games/{gameId}/rounds/{roundNo}` を正式S06に拡張し、DBの保存済み結果から再表示する。応答中断は手動照会、表示失敗は読取り再取得。自動再送・自動照会・保存済みdraft復元は行わない。通常S05からの操作と異常系を実ブラウザで統合検証する。
- STEP09で次回戦・再開・履歴・成績・代打・正式EDIT・修正削除・起点NEWのnextBaseSnapshotとS10復帰を結合する。STEP10で実物・実戦を含む全76条件を最終判定する。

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
