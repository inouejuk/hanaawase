BEGIN TRANSACTION;
CREATE TABLE cards (
    card_id INTEGER PRIMARY KEY NOT NULL CHECK(card_id BETWEEN 1 AND 48),
    month INTEGER NOT NULL CHECK(month BETWEEN 1 AND 12),
    name TEXT NOT NULL CHECK(length(name) > 0),
    card_type TEXT NOT NULL CHECK(card_type IN ('光札', '種札', '短冊札', 'カス札')),
    points INTEGER NOT NULL CHECK(
        (card_type = '光札' AND points = 20) OR
        (card_type = '種札' AND points = 10) OR
        (card_type = '短冊札' AND points = 5) OR
        (card_type = 'カス札' AND points = 1)
    ),
    image_path TEXT NOT NULL
);
INSERT INTO "cards" VALUES(1,1,'松に鶴','光札',20,'cards/01.png');
INSERT INTO "cards" VALUES(2,1,'松に赤短','短冊札',5,'cards/02.png');
INSERT INTO "cards" VALUES(3,1,'松のカス（1）','カス札',1,'cards/03.png');
INSERT INTO "cards" VALUES(4,1,'松のカス（2）','カス札',1,'cards/04.png');
INSERT INTO "cards" VALUES(5,2,'梅に鶯','種札',10,'cards/05.png');
INSERT INTO "cards" VALUES(6,2,'梅に赤短','短冊札',5,'cards/06.png');
INSERT INTO "cards" VALUES(7,2,'梅のカス（1）','カス札',1,'cards/07.png');
INSERT INTO "cards" VALUES(8,2,'梅のカス（2）','カス札',1,'cards/08.png');
INSERT INTO "cards" VALUES(9,3,'桜に幕','光札',20,'cards/09.png');
INSERT INTO "cards" VALUES(10,3,'桜に赤短','短冊札',5,'cards/10.png');
INSERT INTO "cards" VALUES(11,3,'桜のカス（1）','カス札',1,'cards/11.png');
INSERT INTO "cards" VALUES(12,3,'桜のカス（2）','カス札',1,'cards/12.png');
INSERT INTO "cards" VALUES(13,4,'藤に不如帰','種札',10,'cards/13.png');
INSERT INTO "cards" VALUES(14,4,'藤に短冊','短冊札',5,'cards/14.png');
INSERT INTO "cards" VALUES(15,4,'藤のカス（1）','カス札',1,'cards/15.png');
INSERT INTO "cards" VALUES(16,4,'藤のカス（2）','カス札',1,'cards/16.png');
INSERT INTO "cards" VALUES(17,5,'菖蒲に八橋','種札',10,'cards/17.png');
INSERT INTO "cards" VALUES(18,5,'菖蒲に短冊','短冊札',5,'cards/18.png');
INSERT INTO "cards" VALUES(19,5,'菖蒲のカス（1）','カス札',1,'cards/19.png');
INSERT INTO "cards" VALUES(20,5,'菖蒲のカス（2）','カス札',1,'cards/20.png');
INSERT INTO "cards" VALUES(21,6,'牡丹に蝶','種札',10,'cards/21.png');
INSERT INTO "cards" VALUES(22,6,'牡丹に青短','短冊札',5,'cards/22.png');
INSERT INTO "cards" VALUES(23,6,'牡丹のカス（1）','カス札',1,'cards/23.png');
INSERT INTO "cards" VALUES(24,6,'牡丹のカス（2）','カス札',1,'cards/24.png');
INSERT INTO "cards" VALUES(25,7,'萩に猪','種札',10,'cards/25.png');
INSERT INTO "cards" VALUES(26,7,'萩に短冊','短冊札',5,'cards/26.png');
INSERT INTO "cards" VALUES(27,7,'萩のカス（1）','カス札',1,'cards/27.png');
INSERT INTO "cards" VALUES(28,7,'萩のカス（2）','カス札',1,'cards/28.png');
INSERT INTO "cards" VALUES(29,8,'芒に月','光札',20,'cards/29.png');
INSERT INTO "cards" VALUES(30,8,'芒に雁','種札',10,'cards/30.png');
INSERT INTO "cards" VALUES(31,8,'芒のカス（1）','カス札',1,'cards/31.png');
INSERT INTO "cards" VALUES(32,8,'芒のカス（2）','カス札',1,'cards/32.png');
INSERT INTO "cards" VALUES(33,9,'菊に盃','種札',10,'cards/33.png');
INSERT INTO "cards" VALUES(34,9,'菊に青短','短冊札',5,'cards/34.png');
INSERT INTO "cards" VALUES(35,9,'菊のカス（1）','カス札',1,'cards/35.png');
INSERT INTO "cards" VALUES(36,9,'菊のカス（2）','カス札',1,'cards/36.png');
INSERT INTO "cards" VALUES(37,10,'紅葉に鹿','種札',10,'cards/37.png');
INSERT INTO "cards" VALUES(38,10,'紅葉に青短','短冊札',5,'cards/38.png');
INSERT INTO "cards" VALUES(39,10,'紅葉のカス（1）','カス札',1,'cards/39.png');
INSERT INTO "cards" VALUES(40,10,'紅葉のカス（2）','カス札',1,'cards/40.png');
INSERT INTO "cards" VALUES(41,11,'柳に小野道風','光札',20,'cards/41.png');
INSERT INTO "cards" VALUES(42,11,'柳に燕','種札',10,'cards/42.png');
INSERT INTO "cards" VALUES(43,11,'柳に短冊','短冊札',5,'cards/43.png');
INSERT INTO "cards" VALUES(44,11,'柳のカス','カス札',1,'cards/44.png');
INSERT INTO "cards" VALUES(45,12,'桐に鳳凰','光札',20,'cards/45.png');
INSERT INTO "cards" VALUES(46,12,'桐のカス（1）','カス札',1,'cards/46.png');
INSERT INTO "cards" VALUES(47,12,'桐のカス（2）','カス札',1,'cards/47.png');
INSERT INTO "cards" VALUES(48,12,'桐のカス（3）','カス札',1,'cards/48.png');
COMMIT;
