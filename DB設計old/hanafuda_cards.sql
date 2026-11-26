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
    image_large TEXT NOT NULL,
    image_small TEXT NOT NULL
);
INSERT INTO "cards" VALUES(1,1,'松に鶴','光札',20,'cards/01_l.png','cards/01_s.png');
INSERT INTO "cards" VALUES(2,1,'松に赤短','短冊札',5,'cards/02_l.png','cards/02_s.png');
INSERT INTO "cards" VALUES(3,1,'松のカス（1）','カス札',1,'cards/03_l.png','cards/03_s.png');
INSERT INTO "cards" VALUES(4,1,'松のカス（2）','カス札',1,'cards/04_l.png','cards/04_s.png');
INSERT INTO "cards" VALUES(5,2,'梅に鶯','種札',10,'cards/05_l.png','cards/05_s.png');
INSERT INTO "cards" VALUES(6,2,'梅に赤短','短冊札',5,'cards/06_l.png','cards/06_s.png');
INSERT INTO "cards" VALUES(7,2,'梅のカス（1）','カス札',1,'cards/07_l.png','cards/07_s.png');
INSERT INTO "cards" VALUES(8,2,'梅のカス（2）','カス札',1,'cards/08_l.png','cards/08_s.png');
INSERT INTO "cards" VALUES(9,3,'桜に幕','光札',20,'cards/09_l.png','cards/09_s.png');
INSERT INTO "cards" VALUES(10,3,'桜に赤短','短冊札',5,'cards/10_l.png','cards/10_s.png');
INSERT INTO "cards" VALUES(11,3,'桜のカス（1）','カス札',1,'cards/11_l.png','cards/11_s.png');
INSERT INTO "cards" VALUES(12,3,'桜のカス（2）','カス札',1,'cards/12_l.png','cards/12_s.png');
INSERT INTO "cards" VALUES(13,4,'藤に不如帰','種札',10,'cards/13_l.png','cards/13_s.png');
INSERT INTO "cards" VALUES(14,4,'藤に短冊','短冊札',5,'cards/14_l.png','cards/14_s.png');
INSERT INTO "cards" VALUES(15,4,'藤のカス（1）','カス札',1,'cards/15_l.png','cards/15_s.png');
INSERT INTO "cards" VALUES(16,4,'藤のカス（2）','カス札',1,'cards/16_l.png','cards/16_s.png');
INSERT INTO "cards" VALUES(17,5,'菖蒲に八橋','種札',10,'cards/17_l.png','cards/17_s.png');
INSERT INTO "cards" VALUES(18,5,'菖蒲に短冊','短冊札',5,'cards/18_l.png','cards/18_s.png');
INSERT INTO "cards" VALUES(19,5,'菖蒲のカス（1）','カス札',1,'cards/19_l.png','cards/19_s.png');
INSERT INTO "cards" VALUES(20,5,'菖蒲のカス（2）','カス札',1,'cards/20_l.png','cards/20_s.png');
INSERT INTO "cards" VALUES(21,6,'牡丹に蝶','種札',10,'cards/21_l.png','cards/21_s.png');
INSERT INTO "cards" VALUES(22,6,'牡丹に青短','短冊札',5,'cards/22_l.png','cards/22_s.png');
INSERT INTO "cards" VALUES(23,6,'牡丹のカス（1）','カス札',1,'cards/23_l.png','cards/23_s.png');
INSERT INTO "cards" VALUES(24,6,'牡丹のカス（2）','カス札',1,'cards/24_l.png','cards/24_s.png');
INSERT INTO "cards" VALUES(25,7,'萩に猪','種札',10,'cards/25_l.png','cards/25_s.png');
INSERT INTO "cards" VALUES(26,7,'萩に短冊','短冊札',5,'cards/26_l.png','cards/26_s.png');
INSERT INTO "cards" VALUES(27,7,'萩のカス（1）','カス札',1,'cards/27_l.png','cards/27_s.png');
INSERT INTO "cards" VALUES(28,7,'萩のカス（2）','カス札',1,'cards/28_l.png','cards/28_s.png');
INSERT INTO "cards" VALUES(29,8,'芒に月','光札',20,'cards/29_l.png','cards/29_s.png');
INSERT INTO "cards" VALUES(30,8,'芒に雁','種札',10,'cards/30_l.png','cards/30_s.png');
INSERT INTO "cards" VALUES(31,8,'芒のカス（1）','カス札',1,'cards/31_l.png','cards/31_s.png');
INSERT INTO "cards" VALUES(32,8,'芒のカス（2）','カス札',1,'cards/32_l.png','cards/32_s.png');
INSERT INTO "cards" VALUES(33,9,'菊に盃','種札',10,'cards/33_l.png','cards/33_s.png');
INSERT INTO "cards" VALUES(34,9,'菊に青短','短冊札',5,'cards/34_l.png','cards/34_s.png');
INSERT INTO "cards" VALUES(35,9,'菊のカス（1）','カス札',1,'cards/35_l.png','cards/35_s.png');
INSERT INTO "cards" VALUES(36,9,'菊のカス（2）','カス札',1,'cards/36_l.png','cards/36_s.png');
INSERT INTO "cards" VALUES(37,10,'紅葉に鹿','種札',10,'cards/37_l.png','cards/37_s.png');
INSERT INTO "cards" VALUES(38,10,'紅葉に青短','短冊札',5,'cards/38_l.png','cards/38_s.png');
INSERT INTO "cards" VALUES(39,10,'紅葉のカス（1）','カス札',1,'cards/39_l.png','cards/39_s.png');
INSERT INTO "cards" VALUES(40,10,'紅葉のカス（2）','カス札',1,'cards/40_l.png','cards/40_s.png');
INSERT INTO "cards" VALUES(41,11,'柳に小野道風','光札',20,'cards/41_l.png','cards/41_s.png');
INSERT INTO "cards" VALUES(42,11,'柳に燕','種札',10,'cards/42_l.png','cards/42_s.png');
INSERT INTO "cards" VALUES(43,11,'柳に短冊','短冊札',5,'cards/43_l.png','cards/43_s.png');
INSERT INTO "cards" VALUES(44,11,'柳のカス','カス札',1,'cards/44_l.png','cards/44_s.png');
INSERT INTO "cards" VALUES(45,12,'桐に鳳凰','光札',20,'cards/45_l.png','cards/45_s.png');
INSERT INTO "cards" VALUES(46,12,'桐のカス（1）','カス札',1,'cards/46_l.png','cards/46_s.png');
INSERT INTO "cards" VALUES(47,12,'桐のカス（2）','カス札',1,'cards/47_l.png','cards/47_s.png');
INSERT INTO "cards" VALUES(48,12,'桐のカス（3）','カス札',1,'cards/48_l.png','cards/48_s.png');
COMMIT;
