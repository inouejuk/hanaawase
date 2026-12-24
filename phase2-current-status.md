# Phase2 最新状態

**STEP10進行中・MVP完成判定保留**　2026年12月24日 JST

正式名称は「花札」、副題は「花札の得点と記録」。内部名・保存場所は `hanaawase` を維持。[STEP10総括](phase2-step10-results.md)・[D報告](phase2-step10-d-results.md)・[76条件の判定](phase2-step10-conditions.csv) を参照。

## 対象版と検証

- PC2は `main c8d61e8` に検証キット・文書の変更あり。[Dの候補JAR](build/phase2-verification/step10-d/20261224-1443/packet/kit/hanaawase-1.0.0.jar) は不変。SHA-256 `c8f62a5dd9c52302585186b1396763045038fe34d2be6b5bcb14a78414d49449`。午前の[Windows All](build/phase2-verification/runs/20261224-073414-223-All/) の対象・成績はD報告§3参照。PC2の共通CheckはNode未検出で中断。PC1のAllログはこのPCにない。
- [D実機用キット](build/phase2-verification/step10-d/20261224-1443/packet/kit/guide.html) は **20261224-1443**。PC2では `C:\project\hanaawase_test4` 直下から実行する。旧D（CLI拒否）と初版1430（整合性試験不合格、test3）は証拠保全専用。[D報告§7](phase2-step10-d-results.md#7-pc2の実機キット修正)・[再生成](phase2-step10-d/README.md)を参照。
- PC2内で生成・展開し、スマートアプリコントロール有効のまま555件とSQLite JDBCのDLL動作、Edge・Chromeの開始、停止、採取、再開と再採取を確認。別PC転送・回線切断・Windows再起動・人による確認は未実施。手動試験は未使用名と白紙票で始め、実利用DBや旧版の結果と混用しない。

## 再開位置

**PC1への引き継ぎ**　利用者が `phase2-step10-d/` の6件、本書・D報告・総括の計9件をcommit・pushした後、PC1のプロジェクト直下で `git --no-optional-locks status -sb`、`git pull --ff-only origin main`、`powershell.exe -NoProfile -File .\scripts\verify.ps1 Check` の順に確認する。既存の変更や分岐があれば強制更新しない。GitにはPC2の証拠とZIPが入らない。PC1の旧D `20261224-0645/packet/kit` がそろっていれば[手順](phase2-step10-d/README.md)で新規生成できる。PC2と同一ZIPでの転送確認にはD報告§7の現物とSHA-256が必要。

合格24、不合格2、未実施48、実施不能2。[残件一覧](build/phase2-verification/step10-d/20261224-0645/review/pending.csv) と総括§3の担当・条件に従い、同じSTEP10-Dから再開する。

1. 開発者はP2-T32のEdge大規模試験を調査。初回4項目がp95超過、同じJARの追加20回はp95合格。時間帯による遅延の原因・対策が未確定。
2. P2-T37・38は対象版のWindows・Ubuntu両ジョブと証拠を未照合。既存コミットとCIの対応を確認し、今回の差分のcommit・pushには明示承認が必要。実機・実物札・実戦の不足はD報告§4～5を参照。P2-V01～05の対応範囲と限界を維持。
3. P2-T27は旧版の再開不能報告が未解決。複数試合、再起動後の別セッション表示、試合別の再開可否は利用者の再現報告まで保留。その他の利用者指定の保留（手計算、修正・削除後の成績、代打・復帰、実物48枚、2台分離など）も継続する。

手順3～7の仕様変更、Phase3、公開には進まない。正本は採用ルール、[要件§8](phase2-requirements.md)、[画面](phase2-screen-design.md)、[設計§13～14](phase2-design.md)、[試験](phase2-test-cases.md)。
