# Phase2 最新状態

2026-12-15（JST）。**STEP01～08、STEP09-A・B完了。STEP09-C以降は未着手。** [09-B成果と検証記録](phase2-step09-b-results.md)・[09-A成果](phase2-step09-a-results.md)・[STEP08総括第8節](phase2-step08-results.md#8-step09への受渡し)。仕様は[要件](phase2-requirements.md)・[画面設計](phase2-screen-design.md)・[システム設計](phase2-design.md)・[テストケース](phase2-test-cases.md)を参照。

## 到達点と検証

- 正式READYからS01で試合開始、S02～S05で札入力・訂正・確認・NEW保存、S06で回戦結果、S07で累計・順位と次回戦、S08で最終結果、S09で試合一覧と再開、S10で履歴を利用できる。S02の履歴・再開は保留札を保持する。
- Windows `build/phase2-verification/runs/20261214-230429-991-All/` は12月15日00:27にPASS。対象は `main d3f166c` と09-A・Bの作業差分。通常1,216件、配布12件（Chromium 5件を含む）、ローカルCIレポート検査、Phase1単独8,004件、Nodeのデータ・スキーマ検証に合格。手動照会と応答切断後の遷移2件も合格。終了後Checkで入力一致、専用プロセス・ロック解放、実利用DBのハッシュ一致を確認した。
- 次の対象は09-Cの代打・復帰。着手は利用者の指示後とし、09-A・Bのステージ済み・未ステージの変更と未追跡の09-B報告を保全する。
- 切替時は[AGENTS.md](AGENTS.md)と[共通検証環境](ci-setup.md)に従い、Windowsで `powershell.exe -NoProfile -File .\scripts\verify.ps1 Check`。専用DB・home・tmpを使い、通常開発起動を検証に使わない。

## STEP09-C以降への契約

- [設計14.4](phase2-design.md)の分割に従う。参照は `GameService.history(c,id)` の試合全体のSummaryと各確定回戦時点の枠別順位。GET `/games/{g}/summary`、`/history`、`/final`、`/rounds/{r}` はDB・draft・操作記録を変更しない。未完了のfinalはsummaryへ戻す。
- S07・S09から明示POSTでNEWを準備。`GameResumeService.prepare` が同一読取りTXで保存内容、最小未登録番号、前方直近の実担当者・所属・基準を確認する。再開・非連続時等は3人確認が必要。同一対象は既存入力へ案内し、別対象はD04と準備成功後だけ置換する。
- 09-Cは代打・復帰。再開時の無効同枠所属者の例外をS12へ広げず、同一担当者なら入力を維持。09-Dは修正、09-Eは削除・欠番復元、09-Fは個人成績と履歴・画面統合・総合回帰。共通受付・同一更新TXでの競合検証と継続時のnextBaseSnapshot取得・COMMIT後の反映順、rollback時の保持、UNKNOWN・反映失敗時の全更新停止と手動照会を維持する。STEP10で全76条件を最終判定する。

## 残る検証と環境制限

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、05-3結果 A§3/B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | 05-3結果 B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・S01～S09・S10参照表示確認済み／後続範囲未検証 | S01～S09・S10参照、担当確認・EDIT取消、A変更と試合切替のD04はChrome・Edgeで4画面幅と200%表示を確認。実物の同等札照合は未実施 | 09～10 | 後続の業務画面と最終版でモバイル・2台PC・実物札・実戦・手計算を検証する。画像48枚と同等札候補、性能20値・p95・最大値は設計13に従う | [09-B成果](phase2-step09-b-results.md)、[09-A成果](phase2-step09-a-results.md)、[08-C成果](phase2-step08-c-results.md)、[07-C成果](phase2-step07-c-results.md)、[07-B成果](phase2-step07-b-results.md)、[07-A成果](phase2-step07-a-results.md)、[STEP06成果](phase2-step06-results.md)、05-1結果 §8/10、テスト第2/5章・P2-C31～39/70～72 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | 05-1結果 §3/10、05-2結果 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | 05-2結果 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | 05-2結果 A-9/E-3/E-8、05-4結果 A-5、AGENTS.md |
