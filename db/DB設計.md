1. 花札マスタ（cards）
カラム名	内容	例
card_id	札ID（主キー）	1
month	月	1
name	札名	松に鶴
card_type	札種別	光札
points	札点	20
image_large	大きい画像のパス	cards/01_l.png
image_small	小さい画像のパス	cards/01_s.png

2. 試合（games）

3. 参加者（game_players）
game_id	player_code	player_name
100	A	田中
100	B	佐藤
100	C	鈴木

4. 回戦（rounds）

5. 取り札（captured_cards）
game_id	round_no	player_code	card_id
100	1	A	1
100	1	A	3
100	1	B	2
100	1	C	4
100	2	B	1

6. 回戦結果（round_results）

7. 成立役の記録（round_yaku_results）