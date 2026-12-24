# Phase2 最新状態

**STEP10進行中・MVP完成判定保留**　2026年12月24日 JST

正式名称は「花札」、副題は「花札の得点と記録」。内部名・保存場所は `hanaawase` を維持。[STEP10総括](phase2-step10-results.md)・[D報告](phase2-step10-d-results.md)・[76条件の判定](phase2-step10-conditions.csv) を参照。

## 対象版と検証

- `main 7fae17b` と未コミット差分。[DのJAR](build/phase2-verification/step10-d/20261224-0645/candidate-final/hanaawase-1.0.0.jar) は SHA-256 `c8f62a5dd9c52302585186b1396763045038fe34d2be6b5bcb14a78414d49449`。
- [Windows All](build/phase2-verification/runs/20261224-073414-223-All/) は通常1,463・配布17・両レポート検査・Phase1単独8,004・Node合格。終了後Checkは入力一致。Chrome・Edgeの自動確認と復元後の再開に合格。[後処理](build/phase2-verification/step10-d/20261224-0645/release.log) で試験用プロセス・ロックの解放を確認。
- [D実機用キット](build/phase2-verification/step10-d/20261224-0645/packet/kit/guide.html) は試験専用。旧版のキット・[C原本](build/phase2-verification/step10-c/results/record-20261223060649506.json)・実利用DBと混用しない。

## 再開位置

合格24、不合格2、未実施48、実施不能2。[残件一覧](build/phase2-verification/step10-d/20261224-0645/review/pending.csv) と総括§3の担当・条件に従い、同じSTEP10-Dから再開する。

1. 開発者はP2-T32のEdge大規模試験を調査。初回4項目がp95超過、同じJARの追加20回はp95合格。時間帯による遅延の原因・対策が未確定。
2. P2-T37・38の最終版CIはコミット・pushの明示承認待ち。両OSのジョブ・証拠を確認する。実機・実物札・実戦の不足はD報告§4～5を参照。P2-V01～05の対応範囲と限界を維持。
3. P2-T27は旧版の再開不能報告が未解決。複数試合、再起動後の別セッション表示、試合別の再開可否は利用者の再現報告まで保留。その他の利用者指定の保留（手計算、修正・削除後の成績、代打・復帰、実物48枚、2台分離など）も継続する。

手順3～7の仕様変更、Phase3、公開には進まない。正本は採用ルール、[要件§8](phase2-requirements.md)、[画面](phase2-screen-design.md)、[設計§13～14](phase2-design.md)、[試験](phase2-test-cases.md)。
