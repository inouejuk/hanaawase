# Phase2 最新状態

2026年12月15日（JST）。**STEP01～08、STEP09-A～D完了。STEP09-E以降は未着手。** [09-D成果と検証記録](phase2-step09-d-results.md)・[09-C成果](phase2-step09-c-results.md)・[STEP08総括第8節](phase2-step08-results.md#8-step09への受渡し)。仕様は[要件](phase2-requirements.md)・[画面設計](phase2-screen-design.md)・[システム設計](phase2-design.md)・[テストケース](phase2-test-cases.md)を参照。

## 到達点と検証

- 正式READYからS01で試合開始、S02～S05で入力・確認・保存、S06～S08で回戦結果・順位・次回戦・最終結果、S09で一覧と再開、S10で履歴を利用できる。S12の代打・復帰では交代時に所属を、確定時に出場を記録する。
- S02「修正」またはS10の回戦詳細からS11で過去の担当者を確認し、終了試合を含めて1回戦ずつ修正できる。修正取消と継続可能な修正保存では次回戦の入力を維持する。通常応答と手動照会で修正元へ戻れる。
- Windows `build/phase2-verification/runs/20261215-214634-986-All/` は22:36にPASS。対象は `main 03be41b` と09-D作業差分。通常1,370件、配布14件（Chromium 7件を含む）、ローカルCIレポート検査、Phase1単独8,004件、Nodeのデータ・スキーマ検証に合格。重点156件とChrome・Edgeでの表示・保存後GET切断からの復帰も確認した。終了時Checkで入力一致、検証プロセスとロックの解放、実利用DBのハッシュ一致を確認した。
- 次は09-Eの回戦削除・欠番・試合状態の復元。着手は利用者の指示後とし、09-Dの未コミット変更と新規ファイルを保全する。切替時は[AGENTS.md](AGENTS.md)と[共通検証環境](ci-setup.md)に従い、Windowsで `powershell.exe -NoProfile -File .\scripts\verify.ps1 Check`。隔離したDB・home・tmpを使う。

## STEP09-E以降への契約

- [設計14.4](phase2-design.md)の順序を守る。S10の回戦詳細は `/games/{id}/history?round={n}#round-{n}`。確定データは `GameService.history(c,id)` のSummaryと各回戦時点の順位から読む。枠別はseat_no、個人別はplayer_id。親枠は回戦番号で固定する。
- 削除時はD05と必要なD04を使い、対象・起点・両基準と実影響を同一更新TXで照合する。継続できる同一試合のNEWだけ更新後基準を取得・検証し、COMMIT観測・接続終了・結果記録後に同じロック内で反映・公開する。予定担当者を自動変更せず、他試合のNEWを変更しない。rollbackでは旧入力を保持し、UNKNOWNや記録・反映失敗では更新停止と手動照会を維持する。
- 入力対象が変われば事前同意と成功後に旧入力を破棄し、別番号へ札を移さない。新NEWは明示POSTで準備する。`GameResumeService.prepare` で最小未登録番号より前の直近の実担当者から候補を求め、必要な3人確認を経る。無効化済み同枠所属者の例外をS12の通常選択へ広げない。
- 09-Eで削除後の欠番・再開・所属保護の再適用、09-Fで個人成績詳細・履歴統合・総合回帰、STEP10で全76条件を最終判定する。

## 残る検証と環境制限

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、05-3結果 A§3/B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | 05-3結果 B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・S01～S12の実装範囲を表示確認済み／後続範囲未検証 | S01～S09・S10参照と詳細・S11一覧と担当者確認・S12、EDIT取消と保存、A変更・試合切替・代打のD04はChrome・Edgeで4画面幅と200%表示を確認。実物の同等札照合は未実施 | 09～10 | 後続の業務画面と最終版でモバイル・2台PC・実物札・実戦・手計算を検証する。画像48枚と同等札候補、性能20値・p95・最大値は設計13に従う | [09-D成果](phase2-step09-d-results.md)、[09-C成果](phase2-step09-c-results.md)、[09-B成果](phase2-step09-b-results.md)、[09-A成果](phase2-step09-a-results.md)、[08-C成果](phase2-step08-c-results.md)、[07-C成果](phase2-step07-c-results.md)、[07-B成果](phase2-step07-b-results.md)、[07-A成果](phase2-step07-a-results.md)、[STEP06成果](phase2-step06-results.md)、05-1結果 §8/10、テスト第2/5章・P2-C31～39/70～72 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | 05-1結果 §3/10、05-2結果 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | 05-2結果 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | 05-2結果 A-9/E-3/E-8、05-4結果 A-5、AGENTS.md |
