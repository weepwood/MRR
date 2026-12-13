-- Only for an isolated, disposable PostgreSQL test database.
CREATE SCHEMA app;
CREATE TABLE app.mr_archive (id bigint PRIMARY KEY, bah text, sjh text);
CREATE TABLE app.mr_scan (id integer PRIMARY KEY, bah text, sjh text, archive_id bigint, uploadflag integer);
CREATE TABLE app.mr_statistics (bah text, sjh text);
CREATE TABLE app.mr_patient (bah text);
CREATE TABLE app.mr_archive_box_record (bah text, sjh text);
INSERT INTO app.mr_archive VALUES
 (1,'123',NULL),(2,'10000000','10000001'),(3,'10000000','10000002'),
 (4,'456','456'),(5,'0456',NULL),(6,'999','888'),(7,'888','000888'),
 (8,'10001234','10000003'),(9,'10005678','10000003'),
 (10,'10007777','123'),(11,'321','000321'),(12,'10009999','9'),
 (13,'10008888',NULL),(14,'10006666','10000004'),(15,'567','9999');
INSERT INTO app.mr_scan VALUES
 (1,'000321',NULL,NULL,1),
 (2,'10000000',NULL,NULL,1),
 (3,'10000000','10000002',NULL,1),
 (4,'123','10000001',NULL,1),
 (5,'456',NULL,NULL,1),
 (6,'9998',NULL,NULL,1),
 (7,'321',NULL,99,1),
 (8,'321',NULL,11,1),
 (9,'321',NULL,2,1),
 (10,'123',NULL,NULL,0),
 (11,'123',NULL,NULL,NULL),
 (12,NULL,NULL,NULL,1),
 (13,'888','000888',NULL,1),
 (14,'10009999','9',NULL,1),
 (15,'10000000','10000002',3,1),
 (16,'456',NULL,1,1),
 (17,'456',NULL,4,1),
 (18,'9998',NULL,1,1),
 (19,'10000000',NULL,2,1),
 (20,'123','10000001',1,1),
 (21,'999',NULL,NULL,1),
 (22,'321','000321',NULL,1),
 (23,'123',NULL,NULL,1),
 (24,'10001234','10000003',NULL,1),
 (25,'10000000','10000004',NULL,1),
 (26,'10008888',NULL,NULL,1),
 (27,'567','567',15,1),
 (28,'567',NULL,15,1),
 (29,'9999999',NULL,NULL,1),
 (30,'010000000',NULL,NULL,1),
 (100,'321',NULL,NULL,1);
