CREATE TABLE item (id INT PRIMARY KEY, title VARCHAR(100), price VARCHAR(40), html VARCHAR(200),
  tags VARCHAR(100), day VARCHAR(40), body LONGTEXT, owner INT NULL);
INSERT INTO item VALUES
 (1,'first','1,200','<p>Big <b>sale</b> &amp; more</p>','a,b,c','2026-01-02 03:04:05','long one',10),
 (2,'split','15%','plain','x','bad date','long two',20),
 (3,'bad','oops','<br/>line','','2026-02-03 00:00:00',NULL,NULL),
 (4,'drop','7',NULL,NULL,NULL,'',10),
 (5,"O'Neil & co",'-3.5','<script>x</script>y','q,,r','2026-12-31 23:59:59','ünï',30);
CREATE TABLE tag (item_id INT, tag VARCHAR(20), rank_no INT, PRIMARY KEY (item_id, rank_no));
INSERT INTO tag VALUES (1,'red',1),(1,'blue',2),(2,'green',1),(5,'black',1),(5,'white',2);
CREATE TABLE types (id INT PRIMARY KEY, a_tiny TINYINT(1), a_big BIGINT UNSIGNED, a_dec DECIMAL(12,3),
  a_dbl DOUBLE, a_float FLOAT, a_dt DATETIME, a_ts TIMESTAMP NULL, a_date DATE, a_year YEAR, a_bit BIT(1),
  a_json JSON, a_enum ENUM('u','v'), a_text TEXT);
INSERT INTO types VALUES
 (1,1,18446744073709551615,1234.500,0.1,1.5,'2026-05-06 07:08:09','2026-05-06 07:08:09','2026-05-06',2026,b'1','{"k":1}','v','t'),
 (2,0,5,0,0,0,NULL,NULL,NULL,NULL,b'0',NULL,NULL,NULL);
-- For the delta cases. compare.py runs sql/delta-*.sql around each of them.
CREATE TABLE d_owner (id INT PRIMARY KEY, name VARCHAR(50), updated DATETIME);
CREATE TABLE d_item (id INT PRIMARY KEY, title VARCHAR(100), owner INT, active INT, updated DATETIME);
-- For the csv-, mixed- and procedure- cases: a weather service's tables, views and stored procedures.
CREATE TABLE notice (id INT PRIMARY KEY, name VARCHAR(50), empty_day VARCHAR(20), made DATETIME);
INSERT INTO notice VALUES (1,'Storm\\\'s end',NULL,'2026-01-02 03:04:05'),(2,'Frost','','2026-02-03 04:05:06');
CREATE TABLE sensor (reading VARCHAR(20), maker VARCHAR(20), PARTS VARCHAR(50));
INSERT INTO sensor VALUES ('N-R1','Acme','wind,rain'),('L-R2','Volt',NULL),('L-R6','Volt','rain');
CREATE TABLE region (id INT, region VARCHAR(20), path VARCHAR(50), ids VARCHAR(20),
  level1 VARCHAR(50), level2 VARCHAR(50));
INSERT INTO region VALUES (1,'coast','World~Coast','1~7','World','Coast~Cliffs'),
 (2,'valley','World~Valley','1~8','World~Inland','Valley');
CREATE VIEW region_view AS SELECT id, region, path, ids FROM region;
CREATE TABLE alert (reading VARCHAR(20), code VARCHAR(20));
INSERT INTO alert VALUES ('N-R1','x'),('N-R1','y'),('L-R6','z');
CREATE TABLE linked (reading VARCHAR(20));
INSERT INTO linked VALUES ('N-R1'),('L-R2');
DELIMITER //
CREATE PROCEDURE sensor_details() BEGIN SELECT * FROM sensor; END//
CREATE PROCEDURE sensor_areas() BEGIN
  SELECT s.reading, r.level2 AS path, 1 AS active FROM sensor s JOIN region r ON r.id = 1; END//
CREATE PROCEDURE alerts(sep VARCHAR(5)) BEGIN
  SELECT reading, GROUP_CONCAT(code ORDER BY code SEPARATOR ',') AS alerts FROM alert GROUP BY reading; END//
CREATE PROCEDURE several_results() BEGIN
  CREATE TEMPORARY TABLE IF NOT EXISTS work (id INT);
  INSERT INTO work VALUES (1);
  SELECT id, 'first' AS title_s FROM work;
  DELETE FROM work;
  SELECT 'b' AS id, 'second' AS name_s; END//
CREATE PROCEDURE no_result() BEGIN SET @nothing = 1; END//
DELIMITER ;
