# Phase2 最新状態

2026-12-12（日本時間）。基準は `main` の `8f31da3`。STEP06 の変更はローカル作業ツリーにある。仕様・受け入れ条件は要件定義、画面設計、システム設計14.4～14.5、テストケースを参照する。

## 到達点

- STEP01～04の設計、STEP05-1～05-6の基盤を完了。直近の基盤CIはWindows・Ubuntuとも成功。[STEP05-6成果報告](phase2-step05-6-results.md) · [mainのActions](https://github.com/inouejuk/hanaawase/actions/runs/48490870483)
- **STEP06完了。STEP07に着手可能。** S01の人物管理・試合開始、D04による既存NEWからの切替、第1回戦のS02受渡しを配布JARで確認した。WindowsのMaven回帰647件・配布8件、Phase1単独8,004件、Node 2スクリプトが成功。STEP06差分のリモートCIは未実行。[STEP06成果報告](phase2-step06-results.md)
- STEP07は取り札入力・検証・確認、STEP08は計算・保存、STEP09は履歴・成績・修正・再開・代打、STEP10は最終配布・実戦受け入れを担当する。

## 次工程が使う状態と契約

- Windows / JDK21・既定Windows provider・ローカルNTFSで正式READY。S00からS01へ進む。閲覧は正式ReadinessGuard、更新は固定ValidatedDatabase・単一所有・CSRF・トークン・UpdateCoordinatorを使用する。CLI更新は従来の共通DBロックを使用する。
- S01の表示条件切替は一覧だけを取得する。開始前の未送信選択はブラウザ内、送信済みの順序と予定数は単一セッションのGameSetupStateに保持する。
- 試合作成後のNEWには試合ID、第1回戦、予定数、枠順の3人、空のA/B札、段階NEW、participantsConfirmed=true、同じ書込みTXで読んだbaseSnapshotがある。第1回戦の親はA。入力口は `GET /drafts/{id}/a`。STEP07はこの入力枠を引き継ぐ。
- P2-H05／H06の人物管理・試合開始部分を接続。残る担当はSTEP07～09。実業務ごとに既存共通受付を通し、必要な基準比較・検証・更新・次の基準取得を同一接続・同一TXで行う。結果記録後に反映し、rollbackは入力保持、UNKNOWN・コミット後反映失敗は全更新停止。
- 復旧とバックアップは[Phase1利用ガイド](phase1-guide.md)参照。テスト用DB・home・tmpは隔離する。通常配布設定と `run-web-dev.ps1` は実利用homeを参照する。

## 残る検証と環境制限

| 管理ID | 優先度・状態 | 内容 | 担当工程 | 解決条件 | 根拠・箇所 |
|---|---|---|---|---|---|
| P2-V01 | P2・一部確認済み／対応制限 | Windowsの`fsutil`、Ubuntu 24.04の`unix:nlink`、既存DB・排他・終了、Webの安全停止を検証 | 05-6、10 | 対象配布先で権限とFS/providerを再確認する。DB公開・管理記録保存の対応拡張は別途承認が必要 | [05-6成果報告](phase2-step05-6-results.md)、05-3結果 A§3/B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V02 | P2・未検証 | native close/OS資源失敗、実ACL拒否、電源断・ストレージ故障 | 05-6、10 | proxy/IO注入・NOSHARE_READ・実子JVM強制終了の実績と実障害測定を区別し、対応範囲と限界を記録。任意FSや電源断の完全保証を推定しない | 05-3結果 B-12/C-12/R-7、05-4結果 A-3/A-6 |
| P2-V03 | P2・基盤確認済み／最終版未検証 | Maven Wrapper、配布JAR、固定Chromium、両OSのActions結果・件数・artifact、UbuntuループバックとWindows実機の通信切断時の起動・終了・アプリ再起動を確認 | 10最終版 | 最終版のオフライン通し操作を、別PCとOS本体の再起動も含めて再検証する | [05-6成果報告](phase2-step05-6-results.md)、設計13/14.3.6 |
| P2-V04 | P2・S01表示確認済み／後続範囲未検証 | S01はChrome・Edgeで4画面幅と200%表示を確認。S02は初期状態まで | 07～09、10 | 後続の業務画面と最終版でモバイル・2台PC・実物札・実戦・手計算を検証する。画像48枚と同等札候補、性能20値・p95・最大値は設計13に従う | [STEP06成果](phase2-step06-results.md)、05-1結果 §8/10、テスト第2/5章・P2-C31～39/70～72 |
| P2-V05 | P3・未確認 | CIM Windows11 Proとregistry Windows10 Proの差、winver・SSD/物理表示条件、Edge固定候補と実測版の差 | 05-6環境確定、10実機 | winver等で対象環境を確定。05-1のEdge158.0.4370.61の実績を候補.45の合格としない。固定候補の改訂は根拠を記録 | 05-1結果 §3/10、05-2結果 R-4、テスト第2章 |
| P2-M02 | P3・保全／経緯未確認 | 旧PNG削除差分・用途不明生成物の申し送り | 既存資料/生成物を整理する工程 | 過去PNG削除は既存履歴として保持し、復元/削除を推測実行しない。用途不明DB等は用途・絶対パス・必要な承認を確認してから整理。実装の阻害とは区別 | 05-2結果 A-3/A-9/E-8/R-4、AGENTS.md。旧PNGはphase2-test-case_P2-C42、第6章修正内容.png |
| P2-M03 | P3・既知制限 | SLF4J NOP・Node SQLite experimental・Mockito agent等の警告、標準OS一時領域 | 関連する検証工程 | 成功ログ中の警告と不合格を区別し、影響が出た場合だけ根拠を確認。不要な依存更新・警告抑止・既存一時物の無断削除は行わない | 05-2結果 A-9/E-3/E-8、05-4結果 A-5、AGENTS.md |
