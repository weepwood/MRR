-- Only for an isolated, disposable PostgreSQL test database.
CREATE SCHEMA app;
CREATE TABLE app.mr_archive (id bigint PRIMARY KEY, bah text, sjh text);
CREATE TABLE app.mr_scan (id integer PRIMARY KEY, bah text, sjh text, archive_id bigint, uploadflag integer);
CREATE TABLE app.mr_statistics (bah text, sjh text);
CREATE TABLE app.mr_patient (bah text);
CREATE TABLE app.mr_archive_box_record (bah text, sjh text);
INSERT INTO app.mr_archive VALUES
 (1,'123','0001'),(2,'10000000','0002'),(3,'10000000','0003'),
 (4,'456','0004'),(5,'0456','0005'),(6,'999','0006'),(7,'888','00006');
INSERT INTO app.mr_scan VALUES
 (1,'000123',NULL,NULL,1),
 (2,'10000000',NULL,NULL,1),
 (3,'10000000','0003',NULL,1),
 (4,'123','0002',NULL,1),
 (5,'456',NULL,NULL,1),
 (6,'9999',NULL,NULL,1),
 (7,'123',NULL,99,1),
 (8,'123',NULL,1,1),
 (9,'123',NULL,2,1),
 (10,'123',NULL,NULL,0),
 (11,'123',NULL,NULL,NULL),
 (12,NULL,NULL,NULL,1),
 (13,'999','0006',NULL,1),
 (14,'10000000','2',NULL,1),
 (15,'10000000','0003',3,1),
 (16,'456',NULL,1,1),
 (17,'456',NULL,4,1),
 (18,'9999',NULL,1,1),
 (19,'10000000',NULL,2,1),
 (20,'123','0002',1,1),
 (100,'123',NULL,NULL,1);
