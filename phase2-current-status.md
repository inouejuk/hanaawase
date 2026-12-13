# Phase2 最新状態

2026-12-13（日本時間）。基準は `main 103d10c` とSTEP07-Bの作業差分。仕様・受け入れ条件は要件定義、画面設計、システム設計14.4～14.5、テストケースを参照する。

## 到達点

- STEP01～04の設計、STEP05-1～05-6の基盤、[STEP06の人物管理・試合開始](phase2-step06-results.md) を完了。
- **STEP07-B完了。次は07-C（未着手）。** [07-Aの入力](phase2-step07-a-results.md) にS04・S05と訂正処理を接続。[STEP07-Bの実装・検証記録](phase2-step07-b-results.md)
- Windowsで重点179件、Chrome・Edgeの追加表示検査が合格。共通検証 `All` は `build/phase2-verification/runs/20261213-071420-431-All/` でPASS。Maven 676件、配布9件、Phase1単独8,004件、Node 2本が成功し、終了後のCheckで入力一致を確認。Ubuntu・リモートCIは未実施。
- 07-Cで共通制御との統合検証とSTEP08への接続を担当する。計算・保存は08、履歴・成績・正式な修正／再開・代打は09、最終配布・実戦受け入れは10。

## 次工程が使う状態と契約

- Codex切替時は [AGENTS.md](AGENTS.md) の共通検証手順を参照し、Windowsでは `powershell.exe -NoProfile -File .\scripts\verify.ps1 Check` で直近のAllと入力の一致を確認する。開発・検証環境の変更と実行記録は [ci-setup.md](ci-setup.md) に集約した。

- Windows / JDK21・既定Windows provider・ローカルNTFSで正式READY。S00からS01へ進む。閲覧は正式ReadinessGuard、更新は固定ValidatedDatabase・単一所有・CSRF・既存操作トークン契約・UpdateCoordinatorを使用する。CLI更新は従来の共通DBロックを使用する。
- S01の表示切替は一覧のみ取得。試合開始で担当確認済みのNEW（試合ID・第1回戦・予定数・枠順の3人・段階NEW・作成TXのbaseSnapshot）を生成。入力は `GET /drafts/{id}/a` から開始し、`POST /drafts/{id}/selection` でメモリ内だけを更新する。担当者確認が必要なdraftは正当な3人の確認まで入力不可。
- S02～S05はNEW／EDIT共通。保留A/B（nullは保留なし、空リストは0枚）と反映済みA/Bを分ける。Aの実質変更でB・CがあるときはD04で影響を表示し、取消は保留Aを維持。承認後は編集中を含めて旧Bから重複IDだけを外し、A_VALIDに戻す。Bが月別奇数なら訂正まで進めない。
- S04の `GET /drafts/{id}/c` はB_VALID以降で保留なし、`POST /drafts/{id}/confirm-c` でC_CONFIRMEDへ進む。S05の `GET /drafts/{id}/confirm` は現revisionの確認を要求する。各確認で全48枚と補集合を再検証する。D04承認とC確認は既存操作トークンを使う。未反映の変更があれば旧確認では進めない。S05は未保存、計算・保存の入口は無効。
- 07-Cで古い承認・競合・更新停止を統合検証する。P2-H05／H06の保存等は08～09で、同一接続・同一TXの比較・検証・更新・次基準取得と結果記録後の反映を維持する。rollbackは入力保持、UNKNOWN・コミット後反映失敗は全更新停止。
- 復旧とバックアップは[Phase1利用ガイド](phase1-guide.md)参照。テストDB・home・tmpは隔離する。通常配布設定と `run-web-dev.ps1` は実利用homeを参照する。Windowsの生成領域で新規作成が拒否された場合は[07-A成果第7節](phase2-step07-a-results.md)を参照する。

## 残る検証と環境制限

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、05-3結果 A§3/B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | 05-3結果 B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・S01～S05表示確認済み／後続範囲未検証 | S01～S05とA変更のD04はChrome・Edgeで4画面幅と200%表示を確認。実物の同等札照合は未実施 | 08～10 | 後続の業務画面と最終版でモバイル・2台PC・実物札・実戦・手計算を検証する。画像48枚と同等札候補、性能20値・p95・最大値は設計13に従う | [07-B成果](phase2-step07-b-results.md)、[07-A成果](phase2-step07-a-results.md)、[STEP06成果](phase2-step06-results.md)、05-1結果 §8/10、テスト第2/5章・P2-C31～39/70～72 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | 05-1結果 §3/10、05-2結果 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | 05-2結果 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | 05-2結果 A-9/E-3/E-8、05-4結果 A-5、AGENTS.md |
