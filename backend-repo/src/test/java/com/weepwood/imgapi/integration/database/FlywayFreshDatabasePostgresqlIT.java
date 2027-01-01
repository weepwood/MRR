package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Flyway PostgreSQL 16 空数据库生命周期测试")
class FlywayFreshDatabasePostgresqlIT extends PostgresqlIntegrationTestSupport {

    @Test
    @DisplayName("升级仅禁用公开种子凭据并撤销其旧令牌，保留已改密账号")
    void upgradeDisablesPublishedSeedCredentialsWithoutChangingOtherAccounts() throws Exception {
        String sourceUrl = postgresqlJdbcUrl();
        String adminUrl = databaseUrl(sourceUrl, databaseName(sourceUrl));
        String database = "mrr_seed_upgrade_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(sourceUrl, database);
            assertThat(newFlyway(url, "20261129001600").migrate().success).isTrue();
            try (Connection connection = connection(url); Statement sql = connection.createStatement()) {
                sql.executeUpdate("UPDATE app.mr_auth_user SET password_hash='synthetic-changed', password_version=12 WHERE username='admin'");
                String beforeVersion = singleString(sql, "SELECT password_version::text FROM app.mr_auth_user WHERE username='br_admin'");
                var latest = newFlyway(url);
                assertThat(latest.info().pending()).extracting(info -> info.getVersion().getVersion())
                        .contains("20261203020000", "20261204010000", "20261204080000");
                int pending = latest.info().pending().length;
                assertThat(latest.migrate().migrationsExecuted).isEqualTo(pending);
                assertThat(singleString(sql, "SELECT count(*)::text FROM app.mr_auth_user WHERE username IN ('br_admin','doctor1','nurse1') AND password_hash='!mrr-disabled-published-seed-v1!' AND must_change_password")).isEqualTo("3");
                assertThat(singleString(sql, "SELECT password_version::text FROM app.mr_auth_user WHERE username='br_admin'")).isEqualTo(Integer.toString(Integer.parseInt(beforeVersion) + 1));
                assertThat(singleString(sql, "SELECT count(*)::text FROM app.mr_auth_user WHERE username='admin' AND password_hash='synthetic-changed' AND password_version=12")).isEqualTo("1");
                assertThat(singleString(sql, "SELECT count(*)::text FROM app.mr_security_change_audit WHERE event_type='SYSTEM_SEED_DISABLED' AND actor_user_id IS NULL")).isEqualTo("3");
                assertThat(newFlyway(url).migrate().migrationsExecuted).isZero();
            }
        } finally {
            dropDatabase(adminUrl, database);
        }
    }

    @Test
    @DisplayName("空数据库完成全部迁移且第二次执行不重复修改数据")
    void migratesFreshDatabaseAndRerunsSafely() throws Exception {
        String sourceUrl = postgresqlJdbcUrl();
        String adminUrl = databaseUrl(sourceUrl, databaseName(sourceUrl));
        String temporaryDatabase = "mrr_flyway_it_"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        createDatabase(adminUrl, temporaryDatabase);
        try {
            String targetUrl = databaseUrl(sourceUrl, temporaryDatabase);
            Flyway flyway = newFlyway(targetUrl);

            MigrateResult firstMigration = flyway.migrate();

            assertThat(firstMigration.success).isTrue();
            assertThat(firstMigration.migrationsExecuted).isPositive();
            assertThat(flyway.info().applied()).isNotEmpty();
            assertThat(flyway.info().pending()).isEmpty();
            try (Connection connection = connection(targetUrl); Statement sql = connection.createStatement()) {
                assertThat(singleString(sql, "SELECT count(*) FROM app.mrr_shelf_registration_event")).isEqualTo("0");
                assertThat(singleString(sql, "SELECT count(*) FROM app.v_mrr_shelf_registration_current")).isEqualTo("0");
            }
            assertCoreSchemaAndTables(targetUrl);
            createProbeData(targetUrl);

            int appliedBeforeRestart = flyway.info().applied().length;
            Flyway restartedFlyway = newFlyway(targetUrl);
            MigrateResult secondMigration = restartedFlyway.migrate();

            assertThat(secondMigration.success).isTrue();
            assertThat(secondMigration.migrationsExecuted).isZero();
            assertThat(restartedFlyway.info().pending()).isEmpty();
            assertThat(restartedFlyway.info().applied()).hasSize(appliedBeforeRestart);
            assertProbeDataPreserved(targetUrl);
        }
        finally {
            dropDatabase(adminUrl, temporaryDatabase);
        }
    }

    @Test
    @DisplayName("上架号登记服务使用真实 PostgreSQL 保存版本与会话操作者")
    void shelfRegistrationServicePersistsEvidence() throws Exception {
        String adminUrl = postgresqlJdbcUrl();
        String database = "mrr_shelf_service_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(adminUrl, database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(url, postgresqlUsername(), postgresqlPassword());
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var readiness = org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance = org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access = org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor = new com.weepwood.imgapi.common.AuthSession();
            actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var service = new com.weepwood.imgapi.service.ShelfRegistrationService(jdbc,readiness,maintenance,access,true,"ledger,other");
            String artifact = "00000000-0000-4000-8000-000000000001";
            String digest = "a".repeat(64);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tx.execute(status -> service.append("123","ledger",0,"VACANT",artifact)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("证据");
            String ref = tx.execute(status -> service.recordEvidence("123","ledger",0,"VACANT",artifact,digest)).evidenceRef();
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tx.execute(status -> service.append("124","ledger",0,"VACANT",ref)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("证据");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tx.execute(status -> service.append("123","other",0,"VACANT",ref)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("证据");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tx.execute(status -> service.append("123","ledger",0,"ALLOCATED",ref)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("证据");
            var first = tx.execute(status -> service.append("000123","ledger",0,"VACANT",ref));
            assertThat(first.shelfNumber()).isEqualTo("123");
            assertThat(first.actorId()).isEqualTo("42");
            assertThat(first.revision()).isEqualTo(1);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tx.execute(status -> service.append("123","ledger",0,"VACANT",ref)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                tx.execute(status -> service.append("123","ledger",1,"ALLOCATED",ref)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("撤销");
            String revoke = tx.execute(status -> service.recordEvidence("123","ledger",1,"REVOKED",artifact,digest)).evidenceRef();
            tx.execute(status -> service.append("123","ledger",1,"REVOKED",revoke));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.v_mrr_shelf_registration_current",Long.class)).isZero();
            String allocated = tx.execute(status -> service.recordEvidence("123","ledger",2,"ALLOCATED",artifact,digest)).evidenceRef();
            tx.execute(status -> service.append("123","ledger",2,"ALLOCATED",allocated));
            String other = tx.execute(status -> service.recordEvidence("123","other",0,"VACANT",artifact,digest)).evidenceRef();
            tx.execute(status -> service.append("123","other",0,"VACANT",other));
            assertThat(jdbc.queryForList("SELECT state FROM app.v_mrr_shelf_registration_current ORDER BY source_key",String.class))
                    .containsExactly("ALLOCATED","VACANT");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                jdbc.update("DELETE FROM app.mrr_shelf_evidence WHERE evidence_ref=?",ref))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                jdbc.update("INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id) VALUES (125,'ledger',1,'VACANT',?,42)",ref))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var history = service.history("123","ledger",0);
                assertThat(history.events()).extracting(com.weepwood.imgapi.service.ShelfRegistrationService.Event::state)
                        .containsExactly("ALLOCATED","REVOKED","VACANT");
                assertThat(service.history("123","ledger",3).events()).hasSize(2);
                org.mockito.Mockito.verify(access,org.mockito.Mockito.times(2)).require(42L,"system:manage","record:manage");
                for (int i=3; i<53; i++) {
                    final int revision=i;
                    String state = revision%2==1?"REVOKED":"ALLOCATED";
                    String nextRef = tx.execute(status -> service.recordEvidence("123","ledger",revision,state,artifact,digest)).evidenceRef();
                    tx.execute(status -> service.append("123","ledger",revision,state,nextRef));
                }
                var page=service.history("123","ledger",0);
                assertThat(page.events()).hasSize(50);
                assertThat(page.nextBefore()).isEqualTo(4);
                assertThat(service.history("123","ledger",page.nextBefore()).events()).hasSize(3);
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.history("123","ledger",0))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("登录");
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("证据绑定迁移遇到旧无依据登记时失败并保留历史")
    void shelfEvidenceMigrationRefusesUnboundHistory() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_shelf_legacy_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url,"20261209190000").migrate().success).isTrue();
            try (Connection conn=connection(url); Statement sql=conn.createStatement()) {
                sql.executeUpdate("INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id) VALUES (123,'ledger',1,'VACANT','unbound',42)");
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> newFlyway(url).migrate())
                        .isInstanceOf(org.flywaydb.core.api.FlywayException.class);
                assertThat(singleString(sql,"SELECT evidence_ref FROM app.mrr_shelf_registration_event")).isEqualTo("unbound");
                assertThat(singleString(sql,"SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='app' AND c.relname='mrr_shelf_evidence'")).isEqualTo("0");
            }
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("上架号普查批次原子保存、失败回滚和重建服务续查")
    void shelfCensusCheckpointSurvivesFailureAndRestart() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession(); actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var repository=new com.weepwood.imgapi.repository.DataRelationRepository(jdbc);
            var service=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,repository,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),true);
            var disabled=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,repository,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),false);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->disabled.create(1,55)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("关闭");
            var job=tx.execute(t->service.create(1,55));
            long id=Long.parseLong(job.id());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.create(100,200)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("未结束");
            jdbc.execute("CREATE FUNCTION app.synthetic_census_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.shelf_number=25 THEN RAISE EXCEPTION 'synthetic failure'; END IF; RETURN NEW; END $$");
            jdbc.execute("CREATE TRIGGER synthetic_census_failure BEFORE INSERT ON app.mrr_shelf_census_observation FOR EACH ROW EXECUTE FUNCTION app.synthetic_census_failure()");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.advance(id,0)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_shelf_census_observation",Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,id)).isZero();
            assertThat(jdbc.queryForObject("SELECT revision FROM app.mrr_shelf_census_job WHERE id=?",Long.class,id)).isZero();
            jdbc.execute("""
                    CREATE OR REPLACE FUNCTION app.synthetic_census_failure() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.shelf_number=25 THEN RETURN NULL; END IF;
                        RETURN NEW;
                    END $$
                    """);
            assertThatThrownBy(() -> tx.execute(t -> service.advance(id, 0)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("观测");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_shelf_census_observation", Long.class)).isZero();
            assertThat(jdbc.queryForMap("SELECT processed,revision,status FROM app.mrr_shelf_census_job WHERE id=?", id))
                    .containsEntry("processed", 0).containsEntry("revision", 0L).containsEntry("status", "READY");
            jdbc.execute("DROP TRIGGER synthetic_census_failure ON app.mrr_shelf_census_observation");
            var first=tx.execute(t->service.advance(id,0));
            assertThat(first.processed()).isEqualTo(50);
            assertThat(first.status()).isEqualTo("READY");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.advance(id,0)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
            var paused=tx.execute(t->service.transition(id,1,"PAUSE"));
            assertThat(paused.status()).isEqualTo("PAUSED");
            var restarted=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,repository,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),true);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->restarted.advance(id,2)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            tx.execute(t->restarted.transition(id,2,"RESUME"));
            var complete=tx.execute(t->restarted.advance(id,3));
            assertThat(complete.status()).isEqualTo("COMPLETED");
            assertThat(complete.processed()).isEqualTo(55);
            assertThat(jdbc.queryForList("SELECT shelf_number FROM app.mrr_shelf_census_observation WHERE job_id=? ORDER BY shelf_number",Long.class,id))
                .containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1,55).boxed().toList());
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var page=restarted.observations(id,0,50);
                assertThat(page.rows()).hasSize(50);
                assertThat(page.nextAfter()).isEqualTo("50");
                assertThat(restarted.observations(id,50,50).rows()).hasSize(5);
                assertThat(restarted.status(id)).isEqualTo(complete);
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            var second=tx.execute(t->restarted.create(Long.MAX_VALUE,Long.MAX_VALUE));
            long secondId=Long.parseLong(second.id());
            assertThat(tx.execute(t->restarted.advance(secondId,0)).processed()).isEqualTo(1);
            var third=tx.execute(t->restarted.create(100,200));
            long thirdId=Long.parseLong(third.id());
            assertThat(tx.execute(t->restarted.transition(thirdId,0,"CANCEL")).status()).isEqualTo("CANCELLED");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->restarted.advance(thirdId,1)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("影像普查保存全部异常并在稀疏主键与故障下安全续查")
    void scanCensusPersistsAllAnomaliesAndResumes() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_scan_census_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession(); actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var service=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),true);
            var disabled=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),false);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->disabled.create()))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("关闭");
            assertThat(tx.execute(t->service.create()).status()).isEqualTo("COMPLETED");
            long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
            tx.executeWithoutResult(t->{
                jdbc.execute("SET LOCAL session_replication_role = replica");
                jdbc.update("""
                    INSERT INTO app.mr_scan(id,bah,archive_id,uploadflag) OVERRIDING SYSTEM VALUE
                    VALUES (-2,'123',NULL,1),(0,'123',?,1),(3,'123',NULL,0),
                        (8,'10000000',NULL,1),(100,'123',NULL,NULL),(200,'9999',NULL,1)
                    """,archive);
            });
            var job=tx.execute(t->service.create());
            long id=Long.parseLong(job.id());
            assertThat(job.upperId()).isEqualTo(200);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.create()))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("未结束");
            jdbc.execute("CREATE FUNCTION app.synthetic_scan_census_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.scan_id=8 THEN RAISE EXCEPTION 'synthetic failure'; END IF; RETURN NEW; END $$");
            jdbc.execute("CREATE TRIGGER synthetic_scan_census_failure BEFORE INSERT ON app.mrr_scan_census_issue FOR EACH ROW EXECUTE FUNCTION app.synthetic_scan_census_failure()");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.advance(id,0,4)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_scan_census_issue",Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_scan_census_job WHERE id=?",Long.class,id)).isZero();
            jdbc.execute("DROP TRIGGER synthetic_scan_census_failure ON app.mrr_scan_census_issue");
            var first=tx.execute(t->service.advance(id,0,4));
            assertThat(first.processed()).isEqualTo(4);
            assertThat(first.afterId()).isEqualTo(8);
            assertThat(first.anomalyCount()).isEqualTo(2);
            assertThat(first.inactiveCount()).isEqualTo(1);
            assertThat(first.verifiedCount()).isEqualTo(1);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.advance(id,0,4)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
            tx.execute(t->service.transition(id,1,"PAUSE"));
            var restarted=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),true);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->restarted.advance(id,2,4)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            tx.execute(t->restarted.transition(id,2,"RESUME"));
            // New records above the fixed upper boundary do not enter this job.
            jdbc.update("INSERT INTO app.mr_scan(id,bah,uploadflag) OVERRIDING SYSTEM VALUE VALUES (300,'9998',1)");
            var finished=tx.execute(t->restarted.advance(id,3,4));
            assertThat(finished.status()).isEqualTo("COMPLETED");
            assertThat(finished.afterId()).isEqualTo(200);
            assertThat(finished.processed()).isEqualTo(6);
            assertThat(finished.anomalyCount()).isEqualTo(4);
            assertThat(jdbc.queryForList("SELECT scan_id FROM app.mrr_scan_census_issue WHERE job_id=? ORDER BY scan_id",Integer.class,id))
                .containsExactly(-2,8,100,200);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var page=restarted.issues(id,null,2);
                assertThat(page.rows()).extracting(com.weepwood.imgapi.service.ScanCensusService.Issue::scanId).containsExactly(-2,8);
                assertThat(page.nextAfter()).isEqualTo(8);
                assertThat(restarted.issues(id,page.nextAfter(),2).rows()).hasSize(2);
                assertThat(restarted.status(id)).isEqualTo(finished);
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            var second=tx.execute(t->restarted.create());
            long secondId=Long.parseLong(second.id());
            assertThat(second.upperId()).isEqualTo(300);
            assertThat(tx.execute(t->restarted.transition(secondId,0,"CANCEL")).status()).isEqualTo("CANCELLED");
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("两类普查与已有质量任务共享数据库执行准入及冷却")
    void censusGateSerializesAcrossConnectionsAndQualityAdmission() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_gate_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var gate=new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,5000);
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession(); actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var shelf=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,new com.weepwood.imgapi.repository.DataRelationRepository(jdbc),access,readiness,maintenance,gate,true);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,gate,true);
            jdbc.update("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('123',1)");
            long shelfId=Long.parseLong(tx.execute(t->shelf.create(1,51)).id());
            long scanId=Long.parseLong(tx.execute(t->scan.create()).id());
            var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
            try {
                var quality=new com.weepwood.imgapi.service.impl.DataQualityServiceImpl(jdbc,metrics);
                try (Connection lock=ds.getConnection(); Statement sql=lock.createStatement()) {
                    lock.setAutoCommit(false);
                    sql.execute("SELECT pg_advisory_xact_lock(1297240657,1)");
                    org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->shelf.advance(shelfId,0)))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("其他数据治理");
                    org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->scan.advance(scanId,0,1)))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("其他数据治理");
                    org.assertj.core.api.Assertions.assertThatThrownBy(()->quality.submitRun("synthetic-gate",42L))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("其他数据治理");
                    lock.rollback();
                }
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_run WHERE triggered_by='synthetic-gate'",Long.class)).isZero();
                assertThat(tx.execute(t->shelf.advance(shelfId,0)).processed()).isEqualTo(50);
                assertThat(jdbc.queryForObject("SELECT next_allowed_at > clock_timestamp() FROM app.mrr_census_execution_budget",Boolean.class)).isTrue();
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->scan.advance(scanId,0,1)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("冷却");
                // Existing quality admission is allowed during a census cooldown, not during the batch.
                quality.submitRun("synthetic-gate",42L);
                long run=jdbc.queryForObject("SELECT id FROM app.mrr_data_quality_run WHERE triggered_by='synthetic-gate'",Long.class);
                // Clear cooldown in isolated fixture to prove active quality job is independently fenced.
                jdbc.update("UPDATE app.mrr_census_execution_budget SET next_allowed_at='-infinity'");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->scan.advance(scanId,0,1)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("活动数据质量");
                quality.cancelRun(run,42L);
                assertThat(tx.execute(t->scan.advance(scanId,0,1)).processed()).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT next_allowed_at > clock_timestamp() FROM app.mrr_census_execution_budget",Boolean.class)).isTrue();
                assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,shelfId)).isEqualTo(50);
                assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_scan_census_job WHERE id=?",Long.class,scanId)).isEqualTo(1);
            } finally {
                metrics.close();
            }
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("自动普查按所有者授权推进、持久化退避并在撤权或连续失败时暂停")
    void censusAutoWorkerRechecksOwnerAndPersistsBackoff() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_auto_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
            var gate=new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0);
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession(); actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            org.mockito.Mockito.when(access.requireExecutionWrite(42L,"system:manage","record:manage")).thenReturn(actor);
            var shelf=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,new com.weepwood.imgapi.repository.DataRelationRepository(jdbc),access,readiness,maintenance,gate,true);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,gate,true);
            // Apply the same transaction advice used by production Spring services.
            var attributeSource=new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource();
            var advice=new org.springframework.transaction.interceptor.TransactionInterceptor(manager,attributeSource);
            var shelfFactory=new org.springframework.aop.framework.ProxyFactory(shelf); shelfFactory.addAdvice(advice); shelfFactory.setProxyTargetClass(true);
            var scanFactory=new org.springframework.aop.framework.ProxyFactory(scan); scanFactory.addAdvice(advice); scanFactory.setProxyTargetClass(true);
            var shelfProxy=(com.weepwood.imgapi.service.ShelfCensusService)shelfFactory.getProxy();
            var scanProxy=(com.weepwood.imgapi.service.ScanCensusService)scanFactory.getProxy();
            var worker=new com.weepwood.imgapi.service.CensusAutoWorker(jdbc,manager,shelfProxy,scanProxy,readiness,maintenance,true,true,true,1);
            var disabled=new com.weepwood.imgapi.service.CensusAutoWorker(jdbc,manager,shelfProxy,scanProxy,readiness,maintenance,false,true,true,1);
            long manual=Long.parseLong(shelfProxy.create(1,55).id());
            worker.tick();
            assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,manual)).isZero();
            shelfProxy.transition(manual,0,"CANCEL");
            long shelfId=Long.parseLong(shelfProxy.create(1,55,true).id());
            jdbc.update("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('123',1),('456',1)");
            long scanId=Long.parseLong(scanProxy.create(true).id());
            disabled.tick();
            org.mockito.Mockito.when(maintenance.isEnabled()).thenReturn(true);
            worker.tick();
            org.mockito.Mockito.when(maintenance.isEnabled()).thenReturn(false);
            assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,shelfId)).isZero();
            var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
            try {
                var quality=new com.weepwood.imgapi.service.impl.DataQualityServiceImpl(jdbc,metrics);
                org.springframework.test.util.ReflectionTestUtils.setField(quality,"censusAutoWorker",worker);
                try(Connection lock=ds.getConnection();Statement sql=lock.createStatement()) {
                    lock.setAutoCommit(false);
                    sql.execute("SELECT pg_advisory_xact_lock(1297240657,1)");
                    quality.processPending();
                    assertThat(jdbc.queryForObject("SELECT consecutive_failures FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,shelfId)).isZero();
                    assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,shelfId)).isZero();
                    lock.rollback();
                }
                quality.processPending();
                assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_shelf_census_job WHERE id=?",Integer.class,shelfId)).isEqualTo(50);
                quality.processPending();
                assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_scan_census_job WHERE id=?",Long.class,scanId)).isEqualTo(1);
            } finally {
                metrics.close();
            }
            worker.tick();
            assertThat(jdbc.queryForObject("SELECT status FROM app.mrr_shelf_census_job WHERE id=?",String.class,shelfId)).isEqualTo("COMPLETED");
            org.mockito.Mockito.when(access.requireExecutionWrite(42L,"system:manage","record:manage"))
                .thenThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"));
            worker.tick();
            assertThat(jdbc.queryForMap("SELECT status,last_failure,processed FROM app.mrr_scan_census_job WHERE id=?",scanId))
                .containsEntry("status","PAUSED").containsEntry("last_failure","OWNER_UNAUTHORIZED").containsEntry("processed",1L);
            org.mockito.Mockito.doReturn(actor).when(access).requireExecutionWrite(42L,"system:manage","record:manage");
            scanProxy.transition(scanId,2,"RESUME");
            jdbc.execute("CREATE FUNCTION app.auto_scan_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic error'; END $$");
            jdbc.execute("CREATE TRIGGER auto_scan_failure BEFORE INSERT ON app.mrr_scan_census_issue FOR EACH ROW EXECUTE FUNCTION app.auto_scan_failure()");
            // Remaining unlinked scan is an issue. Failures cannot advance its checkpoint.
            for(int n=1;n<=5;n++) {
                worker.tick();
                assertThat(jdbc.queryForMap("SELECT consecutive_failures,last_failure,processed,status FROM app.mrr_scan_census_job WHERE id=?",scanId))
                    .containsEntry("consecutive_failures",n).containsEntry("last_failure","BATCH_FAILED")
                    .containsEntry("processed",1L).containsEntry("status",n==5?"PAUSED":"READY");
                assertThat(jdbc.queryForObject("SELECT next_attempt_at>clock_timestamp() FROM app.mrr_scan_census_job WHERE id=?",Boolean.class,scanId)).isTrue();
                worker.tick();
                assertThat(jdbc.queryForObject("SELECT consecutive_failures FROM app.mrr_scan_census_job WHERE id=?",Integer.class,scanId)).isEqualTo(n);
                if(n<5) jdbc.update("UPDATE app.mrr_scan_census_job SET next_attempt_at='-infinity' WHERE id=?",scanId);
            }
            jdbc.execute("DROP TRIGGER auto_scan_failure ON app.mrr_scan_census_issue");
            scanProxy.transition(scanId,8,"RESUME");
            worker.tick();
            assertThat(jdbc.queryForMap("SELECT status,consecutive_failures,last_failure,processed FROM app.mrr_scan_census_job WHERE id=?",scanId))
                .containsEntry("status","COMPLETED").containsEntry("consecutive_failures",0)
                .containsEntry("last_failure",null).containsEntry("processed",2L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_scan_census_issue WHERE job_id=?",Long.class,scanId)).isEqualTo(2L);
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("普查查询投影保留分类覆盖边界与游标，统计不扫描影像原表")
    void censusQueryProjectionPreservesCoverageAndFilters() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_query_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var gate=new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0);
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession(); actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var shelf=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,new com.weepwood.imgapi.repository.DataRelationRepository(jdbc),access,readiness,maintenance,gate,true);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,gate,true);
            var query=new com.weepwood.imgapi.service.CensusQueryService(jdbc,access,shelf,scan);
            jdbc.update("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('123',1),('456',1),('789',0),('10000000',1)");
            long scanId=Long.parseLong(tx.execute(t->scan.create()).id());
            tx.execute(t->scan.advance(scanId,0,2));
            tx.execute(t->scan.advance(scanId,1,2));
            long shelfId=Long.parseLong(tx.execute(t->shelf.create(8,12)).id());
            tx.execute(t->shelf.advance(shelfId,0));
            long nextShelfId=Long.parseLong(tx.execute(t->shelf.create(100,101)).id());
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var scanSummary=tx.execute(t->query.scanSummary(scanId));
                assertThat(scanSummary.categoryCoverageComplete()).isTrue();
                assertThat(scanSummary.classifiedAnomalies()).isEqualTo(3);
                assertThat(scanSummary.categories()).hasSize(2);
                assertThat(scanSummary.job().inactiveCount()).isEqualTo(1);
                var groups=tx.execute(t->query.scanShelfGroups(scanId,-1,2));
                assertThat(groups.totalAnomalies()).isEqualTo(3);
                assertThat(groups.attributed()).isEqualTo(2);
                assertThat(groups.unresolved()).isEqualTo(1);
                assertThat(groups.unclassified()).isZero();
                assertThat(groups.jobComplete()).isTrue();
                assertThat(groups.page().rows()).extracting(r->r.get("observed_shelf")).containsExactly("0","123");
                assertThat(groups.page().nextCursor()).isEqualTo("123");
                assertThat(tx.execute(t->query.scanShelfGroups(scanId,123,2)).page().rows().getFirst())
                    .containsEntry("observed_shelf","456").containsEntry("observed_count",1L);
                assertThat(tx.execute(t->query.scanShelfIssues(scanId,0,null,50)).rows().getFirst())
                    .containsEntry("candidate_state","IDENTITY_INSUFFICIENT");
                assertThat(tx.execute(t->query.scanShelfIssues(scanId,123,null,50)).rows()).hasSize(1);
                // Attribution is historical, not a lookup of subsequently changed source codes.
                jdbc.update("UPDATE app.mr_scan SET bah='999' WHERE bah='123'");
                assertThat(tx.execute(t->query.scanShelfIssues(scanId,123,null,50)).rows()).hasSize(1);
                assertThat(tx.execute(t->query.scanShelfIssues(scanId,999,null,50)).rows()).isEmpty();
                assertThat(jdbc.queryForList("""
                    SELECT app.scan_census_observed_shelf_v1(b,s,l,c) FROM (VALUES
                    ('000123',NULL,'UNLINKED','NO_CANDIDATE'),
                    ('10000000','000123','UNLINKED','UNIQUE_CANDIDATE'),
                    ('123','456','UNLINKED','CODE_CONFLICT'),
                    ('123',NULL,'UNLINKED','AMBIGUOUS'),
                    ('123',NULL,'LINKED_CODE_CONFLICT','UNIQUE_CANDIDATE'),
                    ('123',NULL,'ACTIVITY_UNKNOWN','NOT_EVALUATED'),
                    ('10000000','9223372036854775808','UNLINKED','NO_CANDIDATE'),
                    ('10000000','9223372036854775807','UNLINKED','NO_CANDIDATE'),
                    ('0',NULL,'UNLINKED','NO_CANDIDATE')
                    ) AS t(b,s,l,c)
                    """,Long.class)).containsExactly(123L,123L,0L,0L,0L,0L,0L,Long.MAX_VALUE,0L);

                var issues=tx.execute(t->query.scanIssues(scanId,null,"UNLINKED","NO_CANDIDATE",1));
                assertThat(issues.rows()).hasSize(1);
                assertThat(issues.nextCursor()).isNotNull();
                assertThat(tx.execute(t->query.scanIssues(scanId,Integer.valueOf(issues.nextCursor()),"UNLINKED","NO_CANDIDATE",1)).rows()).hasSize(1);
                var jobs=tx.execute(t->query.jobs("SHELF",null,1));
                assertThat(jobs.rows().getFirst()).containsEntry("id",Long.toString(nextShelfId));
                assertThat(tx.execute(t->query.jobs("SHELF",Long.valueOf(jobs.nextCursor()),1)).rows().getFirst()).containsEntry("id",Long.toString(shelfId));
                var matrix=tx.execute(t->query.shelfMatrix(shelfId,0,"GAP_UNVERIFIED",3));
                assertThat(matrix.rows()).extracting(r->r.get("shelf_number")).containsExactly("8","9","10");
                assertThat(matrix.nextCursor()).isEqualTo("10");
                assertThat(tx.execute(t->query.shelfMatrix(shelfId,10,"GAP_UNVERIFIED",3)).rows()).extracting(r->r.get("shelf_number")).containsExactly("11","12");
                assertThat(tx.execute(t->query.shelfMatrix(shelfId,0,"VACANT_REGISTERED",10)).rows()).isEmpty();
                assertThat(tx.execute(t->query.shelfSummary(shelfId)).categories()).hasSize(7);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->query.jobs("SCAN;DROP TABLE",null,1)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->query.scanIssues(scanId,null,"unknown",null,10)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
                // Simulate an old job whose category counters predate this migration.
                jdbc.update("DELETE FROM app.mrr_scan_census_category WHERE job_id=?",scanId);
                var uncovered=tx.execute(t->query.scanSummary(scanId));
                assertThat(uncovered.categoryCoverageComplete()).isFalse();
                assertThat(uncovered.job().anomalyCount()).isEqualTo(3);
                assertThat(uncovered.classifiedAnomalies()).isZero();
                jdbc.update("DELETE FROM app.mrr_scan_census_shelf WHERE job_id=?",scanId);
                jdbc.update("UPDATE app.mrr_scan_census_job SET attributed_count=0,unresolved_count=0 WHERE id=?",scanId);
                jdbc.update("UPDATE app.mrr_scan_census_issue SET observed_shelf=NULL WHERE job_id=?",scanId);
                assertThat(tx.execute(t->query.scanShelfGroups(scanId,-1,50)).unclassified()).isEqualTo(3);

            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->query.jobs("SHELF",null,1)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("登录");
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("普查创建幂等键绑定操作者及参数，完成后重放不创建新任务")
    void censusCreationIdempotencyAndVersionControl() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_cmd_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var gate=new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0);
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var shelf=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,new com.weepwood.imgapi.repository.DataRelationRepository(jdbc),access,readiness,maintenance,gate,true);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,gate,true);
            var key=UUID.randomUUID();
            var shelfJob=tx.execute(t->shelf.create(1,2,false,key));
            long shelfId=Long.parseLong(shelfJob.id());
            assertThat(tx.<com.weepwood.imgapi.service.ShelfCensusService.Job>execute(t->shelf.create(1,2,false,key))).isEqualTo(shelfJob);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->shelf.create(1,3,false,key)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("参数");
            var complete=tx.execute(t->shelf.advance(shelfId,0));
            assertThat(complete.status()).isEqualTo("COMPLETED");
            assertThat(tx.<com.weepwood.imgapi.service.ShelfCensusService.Job>execute(t->shelf.create(1,2,false,key))).isEqualTo(complete);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->shelf.advance(shelfId,0)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
            jdbc.update("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('123',1),('456',1)");
            var scanJob=tx.execute(t->scan.create(false,key));
            long scanId=Long.parseLong(scanJob.id());
            assertThat(tx.<com.weepwood.imgapi.service.ScanCensusService.Job>execute(t->scan.create(false,key))).isEqualTo(scanJob);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->scan.create(true,key)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("参数");
            var paused=tx.execute(t->scan.transition(scanId,0,"PAUSE"));
            assertThat(paused.status()).isEqualTo("PAUSED");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->scan.transition(scanId,0,"RESUME")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
            tx.execute(t->scan.transition(scanId,1,"RESUME"));
            var done=tx.execute(t->scan.advance(scanId,2,10));
            assertThat(done.status()).isEqualTo("COMPLETED");
            assertThat(tx.<com.weepwood.imgapi.service.ScanCensusService.Job>execute(t->scan.create(false,key))).isEqualTo(done);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_scan_census_job",Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_shelf_census_job",Long.class)).isEqualTo(1L);
            var another=new com.weepwood.imgapi.common.AuthSession();another.setId(43L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(another);
            var other=tx.execute(t->scan.create(false,key));
            assertThat(other.id()).isNotEqualTo(scanJob.id());
            assertThat(jdbc.queryForObject("SELECT requested_by FROM app.mrr_scan_census_job WHERE id=?",Long.class,Long.parseLong(other.id()))).isEqualTo(43L);
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mrr_scan_census_category", "mrr_scan_census_shelf"})
    @DisplayName("同一高位病案号分离归集，分类或归集漏写时回滚全部投影")
    void scanShelfProjectionSeparatesEncountersAndRollsBack(String projection) throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_shelf_group_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var service=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),true);
            tx.executeWithoutResult(t->{
                jdbc.execute("SET LOCAL session_replication_role = replica");
                jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10004000','7000400'),('10004000','7000401')");
                jdbc.update("INSERT INTO app.mr_scan(bah,sjh,uploadflag) VALUES ('10004000','7000400',1),('10004000','07000400',1),('10004000','7000401',1),('10004000',NULL,1),('123','456',1)");
            });
            long id=Long.parseLong(tx.execute(t->service.create()).id());
            jdbc.execute("CREATE FUNCTION app.synthetic_group_failure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic group failure'; END $$");
            jdbc.execute("CREATE TRIGGER synthetic_group_failure BEFORE INSERT ON app.mrr_scan_census_shelf FOR EACH ROW EXECUTE FUNCTION app.synthetic_group_failure()");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.advance(id,0,2)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
            for(String table:java.util.List.of("mrr_scan_census_issue","mrr_scan_census_category","mrr_scan_census_shelf")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class)).isZero();
            }
            assertThat(jdbc.queryForObject("SELECT processed FROM app.mrr_scan_census_job WHERE id=?",Long.class,id)).isZero();
            jdbc.execute("DROP TRIGGER synthetic_group_failure ON app.mrr_scan_census_shelf");

            // 仅跳过一个分组，其余分组可以正常写入，整批仍须回滚。
            jdbc.execute("CREATE FUNCTION app.skip_one_group() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
            String condition = projection.equals("mrr_scan_census_category")
                    ? "NEW.candidate_state='UNIQUE_CANDIDATE'" : "NEW.observed_shelf=7000400";
            jdbc.execute("CREATE TRIGGER skip_group BEFORE INSERT ON app." + projection
                    + " FOR EACH ROW WHEN (" + condition + ") EXECUTE FUNCTION app.skip_one_group()");
            assertThatThrownBy(() -> tx.execute(t -> service.advance(id, 0, 5)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("汇总");
            assertThat(jdbc.queryForMap("SELECT processed,revision,status FROM app.mrr_scan_census_job WHERE id=?", id))
                    .containsEntry("processed", 0L).containsEntry("revision", 0L).containsEntry("status", "READY");
            for (String table : java.util.List.of("mrr_scan_census_issue", "mrr_scan_census_category", "mrr_scan_census_shelf")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app." + table, Long.class)).isZero();
            }
            jdbc.execute("DROP TRIGGER skip_group ON app." + projection);
            var first = tx.execute(t -> service.advance(id, 0, 1));
            assertThat(first.processed()).isOne();

            // 第二批同时触发旧组累加与新组插入。冲突更新漏写时保留第一批的事实与游标。
            jdbc.execute("CREATE TRIGGER skip_group BEFORE UPDATE ON app." + projection
                    + " FOR EACH ROW EXECUTE FUNCTION app.skip_one_group()");
            assertThatThrownBy(() -> tx.execute(t -> service.advance(id, 1, 2)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("汇总");
            assertThat(jdbc.queryForMap("SELECT processed,revision,after_id FROM app.mrr_scan_census_job WHERE id=?", id))
                    .containsEntry("processed", 1L).containsEntry("revision", 1L).containsEntry("after_id", first.afterId());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_scan_census_issue", Long.class)).isOne();
            for (String table : java.util.List.of("mrr_scan_census_category", "mrr_scan_census_shelf")) {
                assertThat(jdbc.queryForList("SELECT observed_count FROM app." + table, Long.class)).containsExactly(1L);
            }
            jdbc.execute("DROP TRIGGER skip_group ON app." + projection);
            tx.execute(t->service.advance(id,1,2));
            var finished = tx.execute(t->service.advance(id,2,2));
            assertThat(finished.status()).isEqualTo("COMPLETED");
            assertThat(jdbc.queryForObject("SELECT sum(observed_count) FROM app.mrr_scan_census_category WHERE job_id=?", Long.class, id))
                    .isEqualTo(5L);
            var groups=jdbc.queryForList("SELECT observed_shelf,observed_count FROM app.mrr_scan_census_shelf WHERE job_id=? ORDER BY observed_shelf",id);
            assertThat(groups).hasSize(3);
            assertThat(groups.get(0)).containsEntry("observed_shelf",0L).containsEntry("observed_count",2L);
            assertThat(groups.get(1)).containsEntry("observed_shelf",7000400L).containsEntry("observed_count",2L);
            assertThat(groups.get(2)).containsEntry("observed_shelf",7000401L).containsEntry("observed_count",1L);
            assertThat(jdbc.queryForMap("SELECT attributed_count,unresolved_count,anomaly_count FROM app.mrr_scan_census_job WHERE id=?",id))
                .containsEntry("attributed_count",3L).containsEntry("unresolved_count",2L).containsEntry("anomaly_count",5L);
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("普查复核绑定历史观测、版本及当前权限，不修改业务事实")
    void censusReviewRetainsEvidenceAndDecisionHistory() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_review_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var gate=new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0);
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var shelf=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,new com.weepwood.imgapi.repository.DataRelationRepository(jdbc),access,readiness,maintenance,gate,true);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,gate,true);
            var review=new com.weepwood.imgapi.service.CensusReviewService(jdbc,access,readiness,maintenance,true);
            var disabled=new com.weepwood.imgapi.service.CensusReviewService(jdbc,access,readiness,maintenance,false);
            int scanId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('123',1) RETURNING id",Integer.class);
            long job=Long.parseLong(tx.execute(t->scan.create()).id());
            tx.execute(t->scan.advance(job,0,10));
            jdbc.update("""
                INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                VALUES ('00000000-0000-4000-8000-000000000001',124,'synthetic',1,'VACANT',
                        '00000000-0000-4000-8000-000000000002',repeat('a',64),42)
                """);
            jdbc.update("""
                INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id)
                VALUES (124,'synthetic',1,'VACANT','00000000-0000-4000-8000-000000000001',42)
                """);
            long shelfJob=Long.parseLong(tx.execute(t->shelf.create(123,124)).id());
            tx.execute(t->shelf.advance(shelfJob,0));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->disabled.decide("SCAN",job,scanId,0,"CONFIRM")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("关闭");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->review.decide("SCAN",job,scanId+1L,0,"CONFIRM")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不存在");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->review.decide("SCAN",job,scanId,0,"RESOLVE")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            var confirmed=tx.execute(t->review.decide("SCAN",job,scanId,0,"CONFIRM"));
            assertThat(confirmed.status()).isEqualTo("CONFIRMED");
            assertThat(confirmed.actorId()).isEqualTo("42");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->review.decide("SCAN",job,scanId,0,"DEFER")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
            tx.execute(t->review.decide("SCAN",job,scanId,1,"REOPEN"));
            tx.execute(t->review.decide("SCAN",job,scanId,2,"DEFER"));
            tx.execute(t->review.decide("SHELF",shelfJob,123,0,"CONFIRM"));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->review.decide("SHELF",shelfJob,124,0,"CONFIRM")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("无待复核");
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage"))
                .thenThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->review.decide("SCAN",job,scanId,3,"REOPEN")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("denied");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_census_review_event",Long.class)).isEqualTo(4);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var context=tx.execute(t->review.context("SCAN",job,scanId,0));
                assertThat(context.revision()).isEqualTo(3);
                assertThat(context.status()).isEqualTo("DEFERRED");
                assertThat(context.events()).extracting(com.weepwood.imgapi.service.CensusReviewService.Event::status)
                    .containsExactly("DEFERRED","OPEN","CONFIRMED");
                assertThat(tx.execute(t->review.context("SCAN",job,scanId,3)).events()).hasSize(2);
                assertThat(tx.execute(t->review.context("SHELF",shelfJob,123,0)).status()).isEqualTo("CONFIRMED");
                var vacant=tx.execute(t->review.context("SHELF",shelfJob,124,0));
                assertThat(vacant.revision()).isZero();
                assertThat(vacant.reviewable()).isFalse();
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("DELETE FROM app.mrr_census_review_event"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("INSERT INTO app.mrr_census_review_event(job_id,scan_id,revision,status,actor_id) VALUES (?,?,1,'CONFIRMED',42)",job,scanId+1))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanId)).isNull();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_scan_census_issue WHERE job_id=?",Long.class,job)).isEqualTo(1);
            // A newer run does not silently inherit a decision about the older observation.
            org.mockito.Mockito.doReturn(actor).when(access).requireCurrentWrite("system:manage","record:manage");
            long next=Long.parseLong(tx.execute(t->scan.create()).id());
            tx.execute(t->scan.advance(next,0,10));
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                assertThat(tx.execute(t->review.context("SCAN",next,scanId,0)).revision()).isZero();
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("当前普查复验区分关联恢复、编号变化、证据不足与记录不可用")
    void censusRecheckComparesCurrentFactsWithoutResolvingHistory() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_recheck_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var gate=new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0);
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var repo=new com.weepwood.imgapi.repository.DataRelationRepository(jdbc);
            var shelf=new com.weepwood.imgapi.service.ShelfCensusService(jdbc,repo,access,readiness,maintenance,gate,true);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,gate,true);
            var recheck=new com.weepwood.imgapi.service.CensusRecheckService(jdbc,repo,access,maintenance,true);
            var disabled=new com.weepwood.imgapi.service.CensusRecheckService(jdbc,repo,access,maintenance,false);
            int scanId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('123',1) RETURNING id",Integer.class);
            int unresolvedId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,uploadflag) VALUES ('10000001',1) RETURNING id",Integer.class);
            long job=Long.parseLong(tx.execute(t->scan.create()).id());
            tx.execute(t->scan.advance(job,0,10));
            long shelfJob=Long.parseLong(tx.execute(t->shelf.create(123,123)).id());
            tx.execute(t->shelf.advance(shelfJob,0));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->recheck.recheck("SCAN",job,scanId)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("登录");
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->disabled.recheck("SCAN",job,scanId)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("关闭");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->recheck.recheck("SCAN",job,Integer.MAX_VALUE)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不存在");
                assertThat(tx.execute(t->recheck.recheck("SCAN",job,scanId)).outcome()).isEqualTo("CURRENT_LINK_ANOMALY");
                assertThat(tx.execute(t->recheck.recheck("SHELF",shelfJob,123)).outcome()).isEqualTo("OBSERVATION_UNCHANGED");
                long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
                jdbc.update("UPDATE app.mr_scan SET archive_id=? WHERE id=?",archive,scanId);
                var matched=tx.execute(t->recheck.recheck("SCAN",job,scanId));
                assertThat(matched.outcome()).isEqualTo("CURRENT_LINK_MATCH");
                assertThat(matched.identityComparison()).isEqualTo("SAME_SHELF_OBSERVED");
                assertThat(matched.comparisons().getFirst().historical()).isEqualTo("UNLINKED");
                assertThat(matched.comparisons().getFirst().current()).isEqualTo("LINKED_MATCH");
                assertThat(tx.execute(t->recheck.recheck("SHELF",shelfJob,123)).outcome()).isEqualTo("OBSERVATION_CHANGED");
                jdbc.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?",scanId);
                assertThat(tx.execute(t->recheck.recheck("SCAN",job,scanId)).outcome()).isEqualTo("CURRENT_INACTIVE");
                jdbc.update("UPDATE app.mr_scan SET uploadflag=NULL WHERE id=?",scanId);
                assertThat(tx.execute(t->recheck.recheck("SCAN",job,scanId)).outcome()).isEqualTo("CURRENT_ACTIVITY_UNKNOWN");
                jdbc.update("UPDATE app.mr_scan SET bah='124',sjh=NULL,uploadflag=1,archive_id=NULL WHERE id=?",scanId);
                assertThat(tx.execute(t->recheck.recheck("SCAN",job,scanId)).outcome()).isEqualTo("SHELF_CHANGED");
                // A previously unresolvable high-number observation cannot be declared recovered.
                long high=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','125') RETURNING id",Long.class);
                jdbc.update("UPDATE app.mr_scan SET sjh='125',archive_id=? WHERE id=?",high,unresolvedId);
                var insufficient=tx.execute(t->recheck.recheck("SCAN",job,unresolvedId));
                assertThat(insufficient.outcome()).isEqualTo("IDENTITY_EVIDENCE_INSUFFICIENT");
                assertThat(insufficient.identityComparison()).isEqualTo("HISTORICAL_SHELF_UNAVAILABLE");
                jdbc.update("DELETE FROM app.mr_scan WHERE id=?",scanId);
                assertThat(tx.execute(t->recheck.recheck("SCAN",job,scanId)).outcome()).isEqualTo("RECORD_UNAVAILABLE");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_scan_census_issue WHERE job_id=?",Long.class,job)).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_census_review_event",Long.class)).isZero();
                assertThat(jdbc.queryForObject("SELECT master_state FROM app.mrr_shelf_census_observation WHERE job_id=?",String.class,shelfJob)).isEqualTo("ABSENT");
                org.mockito.Mockito.doThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"))
                    .when(access).require(42L,"system:manage","record:manage");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->recheck.recheck("SHELF",shelfJob,123)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("denied");
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("普查证据申请原工单，拒绝过期预览及撤回复核，复用审批执行复验")
    void censusRepairReusesExistingOrderLifecycle() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_census_repair_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var readiness=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class);
            var maintenance=org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            org.mockito.Mockito.when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
            var scan=new com.weepwood.imgapi.service.ScanCensusService(jdbc,access,readiness,maintenance,new com.weepwood.imgapi.service.CensusExecutionGate(jdbc,0),true);
            var review=new com.weepwood.imgapi.service.CensusReviewService(jdbc,access,readiness,maintenance,true);
            var quality=org.mockito.Mockito.mock(com.weepwood.imgapi.service.DataQualityService.class);
            var repair=new com.weepwood.imgapi.service.DataQualityRepairOrderService(jdbc,quality,readiness,maintenance,true,access, org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
            int scanId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,uploadflag,filename) VALUES ('000123',1,'synthetic') RETURNING id",Integer.class);
            int secondId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,uploadflag,filename) VALUES ('000456',1,'synthetic') RETURNING id",Integer.class);
            // Old records with an exact raw match cannot be restored to NULL by the active trigger.
            int exactId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,uploadflag,filename) VALUES ('789',1,'exact') RETURNING id",Integer.class);
            jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000111','7654321')");
            int explicitId=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,sjh,uploadflag,filename) VALUES ('10000222','7654321',1,'explicit') RETURNING id",Integer.class);
            LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive SET bah='10000222' WHERE sjh='7654321'");
            long job=Long.parseLong(tx.execute(t->scan.create()).id());
            tx.execute(t->scan.advance(job,0,10));
            long target=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
            jdbc.update("INSERT INTO app.mr_archive(bah) VALUES ('456')");
            jdbc.update("INSERT INTO app.mr_archive(bah) VALUES ('789')");
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.previewCensus(job,scanId)))
                    .hasMessageContaining("关闭");
                org.springframework.test.util.ReflectionTestUtils.setField(repair,"censusRepairEnabled",true);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.previewCensus(job,scanId)))
                    .hasMessageContaining("先确认");
                tx.execute(t->review.decide("SCAN",job,exactId,0,"CONFIRM"));
                tx.execute(t->review.decide("SCAN",job,explicitId,0,"CONFIRM"));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.previewCensus(job,exactId)))
                    .hasMessageContaining("重新关联");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.previewCensus(job,explicitId)))
                    .hasMessageContaining("上架号触发器");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.proposeCensus(job,exactId,"0".repeat(64),42)))
                    .hasMessageContaining("重新关联");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_repair_order",Long.class)).isZero();
                // Simulate an order created by the earlier build, including its actual fingerprints.
                long legacy=jdbc.queryForObject("""
                    INSERT INTO app.mrr_data_quality_repair_order(scan_id,target_archive_id,source_fingerprint,
                        target_fingerprint,status,proposed_by,entity_type,entity_id,census_job_id,census_review_event_id)
                    SELECT s.id,a.id,encode(sha256(convert_to((to_jsonb(s)-'archive_id')::text,'UTF8')),'hex'),
                        encode(sha256(convert_to(to_jsonb(a)::text,'UTF8')),'hex'),'PROPOSED',42,'mr_scan',s.id,e.job_id,e.id
                    FROM app.mr_scan s JOIN app.mr_archive a ON a.bah=s.bah
                    JOIN app.mrr_census_review_event e ON e.scan_id=s.id WHERE s.id=? AND e.job_id=? RETURNING id
                    """,Long.class,exactId,job);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.approve(legacy,43)))
                    .hasMessageContaining("重新关联");
                assertThat(repair.get(legacy).status()).isEqualTo("PROPOSED");
                jdbc.update("UPDATE app.mrr_data_quality_repair_order SET status='APPROVED',approved_by=43,approved_at=clock_timestamp() WHERE id=?",legacy);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.apply(legacy,43)))
                    .hasMessageContaining("重新关联");
                assertThat(repair.get(legacy).status()).isEqualTo("APPROVED");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,exactId)).isNull();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_repair_event WHERE order_id=?",Long.class,legacy)).isZero();
                tx.execute(t->repair.cancel(legacy,42));
                tx.execute(t->review.decide("SCAN",job,scanId,0,"CONFIRM"));
                var preview=tx.execute(t->repair.previewCensus(job,scanId));
                assertThat(preview.targetArchiveId()).isEqualTo(Long.toString(target));
                jdbc.update("UPDATE app.mr_scan SET filename='changed.synthetic' WHERE id=?",scanId);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.proposeCensus(job,scanId,preview.confirmationToken(),42)))
                    .hasMessageContaining("变化");
                var fresh=tx.execute(t->repair.previewCensus(job,scanId));
                var order=tx.execute(t->repair.proposeCensus(job,scanId,fresh.confirmationToken(),42));
                assertThat(order.issueId()).isNull();
                assertThat(order.censusJobId()).isEqualTo(Long.toString(job));
                assertThat(order.censusReviewEventId()).isNotBlank();
                org.springframework.test.util.ReflectionTestUtils.setField(repair,"censusRepairEnabled",false);
                assertThat(repair.list(order.targetArchiveId(),null,null,43).transitionBlocks())
                    .containsEntry(Long.toString(order.id()),"CENSUS_DISABLED");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.approve(order.id(),43)))
                    .hasMessageContaining("关闭");
                org.springframework.test.util.ReflectionTestUtils.setField(repair,"censusRepairEnabled",true);
                assertThat(repair.list(order.targetArchiveId(),null,null,43).transitionBlocks())
                    .doesNotContainKey(Long.toString(order.id()));
                assertThat(order.status()).isEqualTo("PROPOSED");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanId)).isNull();
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.proposeCensus(job,scanId,fresh.confirmationToken(),42)))
                    .hasMessageContaining("有效修复工单");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.approve(order.id(),42)))
                    .hasMessageContaining("不同");
                tx.execute(t->review.decide("SCAN",job,scanId,1,"REOPEN"));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.approve(order.id(),43)))
                    .hasMessageContaining("先确认");
                tx.execute(t->repair.cancel(order.id(),42));
                tx.execute(t->review.decide("SCAN",job,scanId,2,"CONFIRM"));
                var again=tx.execute(t->repair.previewCensus(job,scanId));
                var next=tx.execute(t->repair.proposeCensus(job,scanId,again.confirmationToken(),42));
                assertThat(next.censusReviewEventId()).isNotEqualTo(order.censusReviewEventId());
                assertThat(tx.execute(t->repair.approve(next.id(),43)).status()).isEqualTo("APPROVED");
                var fixed=new org.springframework.transaction.support.TransactionTemplate(tx.getTransactionManager());
                fixed.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->fixed.execute(t->repair.apply(next.id(),43)))
                    .hasMessageContaining("READ COMMITTED");
                assertThat(repair.get(next.id()).status()).isEqualTo("APPROVED");
                assertThat(tx.execute(t->repair.apply(next.id(),43)).status()).isEqualTo("APPLIED");
                assertThat(tx.execute(t->repair.verify(next.id(),44)).status()).isEqualTo("VERIFIED");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanId)).isEqualTo(target);
                assertThat(tx.execute(t->review.context("SCAN",job,scanId,0)).status()).isEqualTo("CONFIRMED");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_issue",Long.class)).isZero();
                assertThat(jdbc.queryForList("SELECT action FROM app.mrr_data_quality_repair_event WHERE order_id=? ORDER BY id",String.class,next.id()))
                    .containsExactly("PROPOSED","APPROVED","APPLIED","VERIFIED");
                assertThat(tx.execute(t->repair.compensate(next.id(),43)).status()).isEqualTo("COMPENSATED");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanId)).isNull();
                assertThat(jdbc.queryForObject("SELECT bah FROM app.mr_scan WHERE id=?",String.class,scanId)).isEqualTo("000123");
                assertThat(jdbc.queryForList("SELECT action FROM app.mrr_data_quality_repair_event WHERE order_id=? ORDER BY id",String.class,next.id()))
                    .containsExactly("PROPOSED","APPROVED","APPLIED","VERIFIED","COMPENSATED");
                tx.execute(t->review.decide("SCAN",job,secondId,0,"CONFIRM"));
                var secondPreview=tx.execute(t->repair.previewCensus(job,secondId));
                var second=tx.execute(t->repair.proposeCensus(job,secondId,secondPreview.confirmationToken(),42));
                tx.execute(t->repair.approve(second.id(),43));
                LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000123','456')");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->repair.apply(second.id(),43)))
                    .hasMessageContaining("普查修复规则");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,secondId)).isNull();
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("统一身份解析保留矛盾候选，不修改原始数据或历史触发器")
    void archiveIdentityResolverIsBoundedAndConservative() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_identity_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            long low=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('000123') RETURNING id",Long.class);
            long high1=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000000','456') RETURNING id",Long.class);
            long high2=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000000','457') RETURNING id",Long.class);
            java.util.function.BiFunction<String,String,java.util.Map<String,Object>> resolve=(b,h)->
                jdbc.queryForMap("SELECT * FROM app.resolve_archive_identity_v1(?,?)",b,h);
            assertThat(resolve.apply("123",null)).containsEntry("archive_id",low).containsEntry("effective_sjh","123").containsEntry("resolution_state","UNIQUE_MATCH");
            assertThat(resolve.apply("000123","00000123")).containsEntry("archive_id",low);
            assertThat(resolve.apply("123","456")).containsEntry("resolution_state","CODE_CONFLICT").containsEntry("archive_id",null);
            assertThat(resolve.apply("10000000","000456")).containsEntry("archive_id",high1);
            assertThat(resolve.apply("10000000","457")).containsEntry("archive_id",high2);
            assertThat(resolve.apply("10000000",null)).containsEntry("resolution_state","IDENTITY_INSUFFICIENT");
            assertThat(resolve.apply(null,"456")).containsEntry("resolution_state","SHELF_ONLY_CANDIDATE").containsEntry("archive_id",null);
            assertThat(resolve.apply("10000001","456")).containsEntry("resolution_state","CODE_CONFLICT");
            assertThat(resolve.apply("999",null)).containsEntry("resolution_state","NO_MATCH");
            assertThat(resolve.apply("0",null)).containsEntry("resolution_state","INVALID_CODE");
            assertThat(resolve.apply("ABC","456")).containsEntry("resolution_state","INVALID_CODE");
            assertThat(resolve.apply("10000000","9223372036854775808")).containsEntry("resolution_state","INVALID_CODE");
            assertThat(resolve.apply("10000000","9223372036854775807")).containsEntry("resolution_state","NO_MATCH").containsEntry("effective_sjh","9223372036854775807");
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000002','123')");
            assertThat(resolve.apply("123",null)).containsEntry("resolution_state","AMBIGUOUS").containsEntry("archive_id",null);
            jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('789','790')");
            assertThat(resolve.apply("789",null)).containsEntry("resolution_state","CODE_CONFLICT");
            assertThat(resolve.apply("10000003","790")).containsEntry("resolution_state","CODE_CONFLICT");
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000000','000456')");
            assertThat(resolve.apply("10000000","456")).containsEntry("resolution_state","AMBIGUOUS");
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah) SELECT '000123' FROM generate_series(1,10)");
            var saturated=resolve.apply("123",null);
            assertThat(saturated).containsEntry("resolution_state","AMBIGUOUS");
            assertThat(((Number)saturated.get("candidate_count_lower_bound")).intValue()).isBetween(2,4);
            assertThat(jdbc.queryForObject("SELECT bah FROM app.mr_archive WHERE id=?",String.class,low)).isEqualTo("000123");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class)).isEqualTo(16L);
            long upper=jdbc.queryForObject("SELECT max(id) FROM app.mr_archive",Long.class);
            var first=jdbc.queryForList("SELECT * FROM app.archive_identity_census_v1(?,?,?)",0L,upper,2);
            assertThat(first).hasSize(2);
            assertThat(first.getFirst()).containsEntry("master_id",low).containsEntry("resolution_state","AMBIGUOUS");
            var rest=jdbc.queryForList("SELECT * FROM app.archive_identity_census_v1(?,?,?)",first.getLast().get("master_id"),upper,10000);
            assertThat(rest).hasSize(14);
            assertThat(rest.getFirst()).containsEntry("master_id",high2).containsEntry("resolution_state","UNIQUE_MATCH");
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_identity_census_v1(?,?,?)",upper,upper,10)).isEmpty();
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_identity_census_v1(?,?,?)",0L,upper,1)).hasSize(1);

        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("来源对账与单一统计来源支持检查不修改病案主档")
    void archiveSourceReconciliationIsReadOnly() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_source_preview_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            long master=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
            int first=LegacyArchiveRows.queryForObject(jdbc, "INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages,date) VALUES ('000123',?,'Synthetic A','Other',10,'2026/1/1') RETURNING id",Integer.class,master);
            int second=LegacyArchiveRows.queryForObject(jdbc, "INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages,date) VALUES ('123',?,'Other','Synthetic B',10,'2026-01-01') RETURNING id",Integer.class,master);
            jdbc.update("UPDATE app.mr_archive SET patient_name='Synthetic A' WHERE id=?",master);
            var rows=jdbc.queryForList("SELECT * FROM app.archive_source_reconciliation_v1('STATISTICS',0,?,100)",second);
            assertThat(rows).hasSize(2);
            assertThat(rows.getFirst()).containsEntry("candidate_archive_id",master).containsEntry("link_state","LINKED_MATCH");
            assertThat(jdbc.queryForObject("SELECT candidate_field_states->>'inpatient_department' FROM app.archive_source_reconciliation_v1('STATISTICS',0,?,1)",String.class,first)).isEqualTo("DIFFERENT");
            assertThat(jdbc.queryForObject("SELECT candidate_field_states->>'archive_date' FROM app.archive_source_reconciliation_v1('STATISTICS',0,?,1)",String.class,first)).isEqualTo("MATCH");
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_statistics_support_v1(?)",master))
                .containsEntry("support_state","NO_SINGLE_SOURCE_SUPPORT_OBSERVED").containsEntry("linked_count_lower_bound",2);
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_source_reconciliation_v1('STATISTICS',?,?,1)",first,second))
                .extracting(r->r.get("source_id")).containsExactly((long)second);
            assertThat(jdbc.queryForObject("SELECT app.archive_statistics_field_states_v1(jsonb_populate_record(NULL::app.mr_statistics,jsonb_build_object('pages',-1,'date','bad')),a)->>'page_count' FROM app.mr_archive a WHERE id=?",String.class,master)).isEqualTo("INVALID_SOURCE");
            assertThat(jdbc.queryForObject("SELECT app.archive_statistics_field_states_v1(jsonb_populate_record(NULL::app.mr_statistics,jsonb_build_object('date','bad')),a)->>'archive_date' FROM app.mr_archive a WHERE id=?",String.class,master)).isEqualTo("INVALID_SOURCE");
            jdbc.update("INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages,date) VALUES ('123',?,'Synthetic A','Synthetic B',10,'2026-01-01')",master);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_statistics_support_v1(?)",master))
                .containsEntry("support_state","SINGLE_SOURCE_SUPPORT_OBSERVED");
            jdbc.update("INSERT INTO app.mr_statistics(bah,archive_id) SELECT '123',? FROM generate_series(1,51)",master);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_statistics_support_v1(?)",master))
                .containsEntry("support_state","LIMIT_REACHED").containsEntry("linked_count_lower_bound",51);
            long box=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no) VALUES ('789','SYNTHETIC') RETURNING id",Long.class);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_source_reconciliation_v1('BOX',0,?,1)",box))
                .containsEntry("proposal_state","MASTER_CANDIDATE_REVIEW").containsEntry("candidate_archive_id",null);
            long target=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('789') RETURNING id",Long.class);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_source_reconciliation_v1('BOX',0,?,1)",box))
                .containsEntry("proposal_state","LINK_CANDIDATE").containsEntry("candidate_archive_id",target);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,box)).isNull();
            long high=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','456') RETURNING id",Long.class);
            long shelfOnly=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(sjh,box_no) VALUES ('456','SYNTHETIC') RETURNING id",Long.class);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_source_reconciliation_v1('BOX',?,?,1)",box,shelfOnly))
                .containsEntry("resolution_state","SHELF_ONLY_CANDIDATE").containsEntry("proposal_state","REVIEW_REQUIRED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,shelfOnly)).isEqualTo(high);
            LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive SET bah='124' WHERE id=?",master);
            long replacement=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_source_reconciliation_v1('STATISTICS',0,?,1)",first))
                .containsEntry("current_archive_id",master).containsEntry("candidate_archive_id",replacement)
                .containsEntry("link_state","LINKED_WRONG_TARGET").containsEntry("proposal_state","REVIEW_REQUIRED");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForList("SELECT * FROM app.archive_source_reconciliation_v1('SCAN',0,7,100)")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForList("SELECT * FROM app.archive_source_reconciliation_v1('BOX',0,7,1001)")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT patient_name FROM app.mr_archive WHERE id=?",String.class,master)).isEqualTo("Synthetic A");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_statistics WHERE id=?",Long.class,first)).isEqualTo(master);
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var service=new com.weepwood.imgapi.service.ArchiveReconciliationService(jdbc,access);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.page("MASTER",null,null,1)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("登录");
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var page=tx.execute(t->service.page("MASTER",null,null,1));
                assertThat(page.rows()).hasSize(1);
                assertThat(page.rows().getFirst().get("id")).isInstanceOf(String.class);
                assertThat(page.nextCursor()).isEqualTo(page.rows().getFirst().get("id"));
                long newMaster=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('999') RETURNING id",Long.class);
                var next=tx.execute(t->service.page("MASTER",Long.valueOf(page.nextCursor()),Long.valueOf(page.upperId()),100));
                assertThat(next.upperId()).isEqualTo(page.upperId());
                assertThat(next.nextCursor()).isNull();
                assertThat(next.rows()).noneMatch(r->Long.toString(newMaster).equals(r.get("id")));
                var stats=tx.execute(t->service.page("STATISTICS",null,null,1));
                assertThat(stats.rows().getFirst()).containsEntry("current_archive_id",Long.toString(master))
                    .containsEntry("candidate_archive_id",Long.toString(replacement)).containsEntry("link_state","LINKED_WRONG_TARGET");
                assertThat(stats.rows().getFirst()).containsKey("patient_name_state").doesNotContainKeys("patient_name","bah","sjh","candidate_field_states");
                var boxesPage=tx.execute(t->service.page("BOX",null,null,100));
                assertThat(boxesPage.rows()).hasSize(2);
                assertThat(tx.<java.util.Map<String,Object>>execute(t->service.support(master))).containsEntry("master_id",Long.toString(master));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.page("MASTER",1L,null,50)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
                org.mockito.Mockito.doThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"))
                    .when(access).require(42L,"system:manage","record:manage");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.support(master)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("denied");
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }

        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("建档及融合预演保留来源差异，阻止编号冲突及超限")
    void archiveFusionPreviewNeverAuthorizesWrites() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_fusion_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            long master=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
            int first=LegacyArchiveRows.queryForObject(jdbc, "INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages) VALUES ('000123',?,'Synthetic A','Synthetic B',10) RETURNING id",Integer.class,master);
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages) VALUES ('123',?,'Other','Synthetic B',10)",master);
            jdbc.update("UPDATE app.mr_archive SET inpatient_department=NULL WHERE id=?",master);
            String sql="SELECT * FROM app.archive_fusion_preview_v1('STATISTICS',?)";
            var preview=jdbc.queryForList(sql,first);
            assertThat(preview).hasSize(9).allSatisfy(r->{
                assertThat(r).containsEntry("plan_state","EXISTING_MASTER_REVIEW").containsEntry("statistics_count_lower_bound",2)
                    .containsEntry("candidate_archive_id",master).containsEntry("allocation_state","UNKNOWN");
            });
            java.util.function.Function<String,String> action=field->jdbc.queryForObject(
                "SELECT field_action FROM app.archive_fusion_preview_v1('STATISTICS',?) WHERE field_name=?",String.class,first,field);
            assertThat(action.apply("patient_name")).isEqualTo("CONFLICT_REVIEW");
            assertThat(action.apply("inpatient_department")).isEqualTo("FILL_REVIEW");
            assertThat(action.apply("page_count")).isEqualTo("KEEP_MATCH");
            assertThat(action.apply("device_id")).isEqualTo("NO_SOURCE_VALUE");
            jdbc.update("INSERT INTO app.mr_statistics(bah,archive_id,date) VALUES ('123',?,'invalid-date')",master);
            assertThat(action.apply("archive_date")).isEqualTo("INVALID_SOURCE_REVIEW");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update(
                "INSERT INTO app.mr_statistics(bah,archive_id,pages) VALUES ('123',?,-1)",master))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("""
                SELECT app.archive_statistics_field_states_v1(
                    jsonb_populate_record(NULL::app.mr_statistics,jsonb_build_object('pages',-1)),a)->>'page_count'
                FROM app.mr_archive a WHERE id=?
                """,String.class,master)).isEqualTo("INVALID_SOURCE");
            var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var service=new com.weepwood.imgapi.service.ArchiveReconciliationService(jdbc,access);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.fusionPreview("STATISTICS",first)))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("登录");
            var actor=new com.weepwood.imgapi.common.AuthSession();actor.setId(42L);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var result=tx.execute(t->service.fusionPreview("STATISTICS",first));
                assertThat(result.summary()).containsEntry("source_id",Integer.toString(first))
                    .containsEntry("candidate_archive_id",Long.toString(master)).doesNotContainKeys("bah","sjh","patient_name");
                assertThat(result.fields()).hasSize(9).allSatisfy(f->assertThat(f).containsOnlyKeys("field_name","field_action","distinct_value_count_lower_bound"));
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.fusionPreview("STATISTICS",Integer.MAX_VALUE)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不存在");
                org.mockito.Mockito.doThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"))
                    .when(access).require(42L,"system:manage","record:manage");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.fusionPreview("STATISTICS",first)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("denied");
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }

            assertThat(jdbc.queryForObject("SELECT inpatient_department FROM app.mr_archive WHERE id=?",String.class,master)).isNull();
            long box=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no) VALUES ('789','SYNTHETIC') RETURNING id",Long.class);
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_fusion_preview_v1('BOX',?)",box))
                .hasSize(9).allSatisfy(r->assertThat(r).containsEntry("plan_state","CREATE_EVIDENCE_REQUIRED").containsEntry("field_action","NO_SOURCE_VALUE"));
            jdbc.update("""
                INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                VALUES ('00000000-0000-4000-8000-000000000011',789,'synthetic',1,'VACANT',
                        '00000000-0000-4000-8000-000000000012',repeat('a',64),42)
                """);
            jdbc.update("""
                INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id)
                VALUES (789,'synthetic',1,'VACANT','00000000-0000-4000-8000-000000000011',42)
                """);
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_fusion_preview_v1('BOX',?)",box))
                .hasSize(9).allSatisfy(r->assertThat(r).containsEntry("plan_state","EVIDENCE_CONFLICT")
                    .containsEntry("allocation_state","VACANT").containsEntry("field_action","BLOCKED")
                    .containsEntry("distinct_value_count_lower_bound",null));

            long high=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','456') RETURNING id",Long.class);
            long shelfOnly=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(sjh,box_no) VALUES ('456','SYNTHETIC') RETURNING id",Long.class);
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_fusion_preview_v1('BOX',?)",shelfOnly))
                .allSatisfy(r->assertThat(r).containsEntry("plan_state","IDENTITY_REVIEW_REQUIRED").containsEntry("field_action","BLOCKED"));
            int highStats=jdbc.queryForObject("INSERT INTO app.mr_statistics(bah,sjh,archive_id) VALUES ('10000001','456',?) RETURNING id",Integer.class,high);
            assertThat(jdbc.queryForList(sql,highStats)).hasSize(9).allSatisfy(r->assertThat(r)
                .containsEntry("plan_state","EXISTING_MASTER_REVIEW").containsEntry("shelf_only_count_lower_bound",1));
            // The legacy box trigger re-resolves on insert. Change the BAH on the
            // shelf-only claim through normal DML; the same shelf still resolves
            // to the old master but the two sources now disagree on identity.
            LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive_box_record SET bah='10000002' WHERE id=?",shelfOnly);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,shelfOnly)).isEqualTo(high);
            assertThat(jdbc.queryForList(sql,highStats)).hasSize(9).allSatisfy(r->assertThat(r)
                .containsEntry("plan_state","EVIDENCE_CONFLICT").containsEntry("conflicting_count_lower_bound",1)
                .containsEntry("field_action","BLOCKED"));
            jdbc.update("UPDATE app.mr_archive_box_record SET bah=NULL WHERE id=?",shelfOnly);
            long invalidBox=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no) VALUES ('INVALID','SYNTHETIC') RETURNING id",Long.class);
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_fusion_preview_v1('BOX',?)",invalidBox))
                .hasSize(9).allSatisfy(r->assertThat(r).containsEntry("identity_state","INVALID_CODE")
                    .containsEntry("plan_state","IDENTITY_REVIEW_REQUIRED").containsEntry("field_action","BLOCKED"));
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000002','123')");
            assertThat(jdbc.queryForList(sql,first)).allSatisfy(r->assertThat(r).containsEntry("plan_state","IDENTITY_REVIEW_REQUIRED").containsEntry("field_action","BLOCKED"));
            // Independently verify the limit branch on an unambiguous identity.
            jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,archive_id) SELECT '10000001','456',? FROM generate_series(1,51)",high);
            assertThat(jdbc.queryForList(sql,highStats)).hasSize(9).allSatisfy(r->assertThat(r)
                .containsEntry("plan_state","LIMIT_REACHED").containsEntry("statistics_count_lower_bound",51).containsEntry("field_action","BLOCKED"));
            assertThat(jdbc.queryForList(sql,Integer.MAX_VALUE)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE bah='789'",Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,box)).isNull();
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("身份核心只提出整行统计来源候选，不自动确认权威或改写业务数据")
    void archiveStatisticsCandidateIsNotAuthority() throws Exception {
        String adminUrl = postgresqlJdbcUrl();
        String database = "mrr_source_candidate_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(adminUrl, database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(url, postgresqlUsername(), postgresqlPassword());
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
            String query = "SELECT * FROM app.archive_statistics_candidate_v1(?)";
            long master = jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id", Long.class);
            assertThat(jdbc.queryForList(query, Long.MAX_VALUE)).isEmpty();
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "NO_LINKED_STATISTICS")
                    .containsEntry("candidate_statistics_id", null).containsEntry("linked_count_lower_bound", 0);
            int source = LegacyArchiveRows.queryForObject(jdbc, """
                    INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages,date)
                    VALUES ('000123',?,'Synthetic A','Synthetic B',10,'2026-01-01') RETURNING id
                    """, Integer.class, master);
            jdbc.update("UPDATE app.mr_archive SET patient_name='Legacy snapshot' WHERE id=?", master);
            String before = jdbc.queryForObject("SELECT to_jsonb(a)::text FROM app.mr_archive a WHERE id=?", String.class, master);
            String sourceBefore = jdbc.queryForObject("SELECT to_jsonb(s)::text FROM app.mr_statistics s WHERE id=?", String.class, source);
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "SINGLE_SOURCE_CANDIDATE")
                    .containsEntry("candidate_statistics_id", source).containsEntry("linked_count_lower_bound", 1)
                    .containsOnlyKeys("master_id", "selection_state", "candidate_statistics_id", "linked_count_lower_bound", "rule_version");
            assertThat(jdbc.queryForObject("SELECT to_jsonb(a)::text FROM app.mr_archive a WHERE id=?", String.class, master)).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT to_jsonb(s)::text FROM app.mr_statistics s WHERE id=?", String.class, source)).isEqualTo(sourceBefore);
            var access = org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var service = new com.weepwood.imgapi.service.ArchiveReconciliationService(jdbc, access);
            var tx = new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            tx.setReadOnly(true);
            var actor = new com.weepwood.imgapi.common.AuthSession();
            actor.setId(42L);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                assertThat(tx.<java.util.Map<String,Object>>execute(t -> service.support(master)))
                        .containsEntry("selection_state", "SINGLE_SOURCE_CANDIDATE")
                        .containsEntry("candidate_statistics_id", Integer.toString(source))
                        .containsEntry("selection_rule_version", 1)
                        .doesNotContainKeys("patient_name", "bah", "sjh");
                org.mockito.Mockito.doThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"))
                        .when(access).require(42L,"system:manage","record:manage");
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.execute(t -> service.support(master)))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("denied");
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            jdbc.update("UPDATE app.mr_statistics SET date='invalid-date' WHERE id=?", source);
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "INVALID_STATISTICS")
                    .containsEntry("candidate_statistics_id", null);
            jdbc.update("UPDATE app.mr_statistics SET date='2026-01-01' WHERE id=?", source);
            int duplicate = LegacyArchiveRows.queryForObject(jdbc, """
                    INSERT INTO app.mr_statistics(bah,archive_id,patientname,inpatientdepartment,pages,date)
                    VALUES ('123',?,'Synthetic A','Synthetic B',10,'2026-01-01') RETURNING id
                    """, Integer.class, master);
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "MULTIPLE_LINKED_SOURCES")
                    .containsEntry("candidate_statistics_id", null).containsEntry("linked_count_lower_bound", 2);
            jdbc.update("DELETE FROM app.mr_statistics WHERE id=?", duplicate);
            // Keep the original legacy resolver on an existing explicit shelf;
            // otherwise a shelf-only import can create a second master first.
            jdbc.update("UPDATE app.mr_archive SET sjh='123' WHERE id=?", master);
            long conflictingBox = jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(sjh,box_no) VALUES ('123','SYNTHETIC') RETURNING id", Long.class);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?", Long.class, conflictingBox)).isEqualTo(master);
            LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive_box_record SET bah='10000002' WHERE id=?", conflictingBox);
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "EVIDENCE_CONFLICT")
                    .containsEntry("candidate_statistics_id", null);
            jdbc.update("DELETE FROM app.mr_archive_box_record WHERE id=?", conflictingBox);
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                    VALUES ('00000000-0000-4000-8000-000000000021',123,'synthetic',1,'VACANT',
                            '00000000-0000-4000-8000-000000000022',repeat('a',64),42)
                    """);
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id)
                    VALUES (123,'synthetic',1,'VACANT','00000000-0000-4000-8000-000000000021',42)
                    """);
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "EVIDENCE_CONFLICT")
                    .containsEntry("candidate_statistics_id", null);
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000002','000123')");
            assertThat(jdbc.queryForMap(query, master)).containsEntry("selection_state", "IDENTITY_REVIEW_REQUIRED")
                    .containsEntry("candidate_statistics_id", null);
            long high = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000003','456') RETURNING id", Long.class);
            jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,archive_id) SELECT '10000003','456',? FROM generate_series(1,51)", high);
            assertThat(jdbc.queryForMap(query, high)).containsEntry("selection_state", "LIMIT_REACHED")
                    .containsEntry("candidate_statistics_id", null).containsEntry("linked_count_lower_bound", 51);
        } finally {
            dropDatabase(adminUrl, database);
        }
    }

    @Test
    @DisplayName("患者住院来源一对一候选保守对账，不修改历史患者或病案")
    void patientEncounterReconciliationIsConservative() throws Exception {
        String adminUrl = postgresqlJdbcUrl();
        String database = "mrr_patient_relation_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(adminUrl, database);
            assertThat(newFlyway(url, "20261210090000").migrate().success).isTrue();
            var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(url, postgresqlUsername(), postgresqlPassword());
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
            long low = jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id", Long.class);
            int patient = jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('000123','Synthetic') RETURNING id", Integer.class);
            String before = jdbc.queryForObject("SELECT to_jsonb(p)::text FROM app.mr_patient p WHERE id=?", String.class, patient);
            assertThat(newFlyway(url).migrate().success).isTrue();
            String q = "SELECT * FROM app.archive_patient_reconciliation_v1(?,?,1)";
            java.util.function.IntFunction<java.util.Map<String,Object>> row = id -> jdbc.queryForMap(q, (long)id-1, (long)id);
            assertThat(row.apply(patient)).containsEntry("candidate_archive_id", low)
                    .containsEntry("proposal_state","PATIENT_LINK_CANDIDATE").containsEntry("current_archive_id",null)
                    .containsEntry("peer_count_lower_bound",1);
            assertThat(jdbc.queryForObject("SELECT (to_jsonb(p)-'archive_id'-'sjh')::text FROM app.mr_patient p WHERE id=?",String.class,patient)).isEqualTo(before);
            int duplicate = jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('123','Synthetic revised') RETURNING id",Integer.class);
            assertThat(row.apply(patient)).containsEntry("proposal_state","PATIENT_MULTIPLE_SOURCES").containsEntry("candidate_archive_id",null);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",duplicate);
            long first = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','456') RETURNING id",Long.class);
            long second = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','457') RETURNING id",Long.class);
            int p1 = jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh) VALUES ('10000001','456') RETURNING id",Integer.class);
            int p2 = jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh) VALUES ('10000001','457') RETURNING id",Integer.class);
            assertThat(row.apply(p1)).containsEntry("candidate_archive_id",first).containsEntry("proposal_state","PATIENT_LINK_CANDIDATE");
            assertThat(row.apply(p2)).containsEntry("candidate_archive_id",second).containsEntry("proposal_state","PATIENT_LINK_CANDIDATE");
            int unknown = jdbc.queryForObject("INSERT INTO app.mr_patient(bah) VALUES ('10000001') RETURNING id",Integer.class);
            assertThat(row.apply(unknown)).containsEntry("resolution_state","IDENTITY_INSUFFICIENT").containsEntry("candidate_archive_id",null);
            assertThat(row.apply(p1)).containsEntry("proposal_state","PATIENT_MULTIPLE_SOURCES").containsEntry("candidate_archive_id",null);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",unknown);
            jdbc.update("UPDATE app.mr_patient SET archive_id=? WHERE id=?",second,p1);
            assertThat(row.apply(p1)).containsEntry("link_state","LINKED_WRONG_TARGET").containsEntry("candidate_archive_id",null);
            assertThat(row.apply(p2)).containsEntry("proposal_state","PATIENT_MULTIPLE_SOURCES").containsEntry("candidate_archive_id",null);
            jdbc.update("UPDATE app.mr_patient SET archive_id=NULL WHERE id=?",p1);
            jdbc.update("UPDATE app.mr_patient SET archive_id=? WHERE id=?",first,p1);
            assertThat(row.apply(p1)).containsEntry("link_state","LINKED_MATCH").containsEntry("proposal_state","ALREADY_LINKED");
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("UPDATE app.mr_patient SET archive_id=? WHERE id=?",Long.MAX_VALUE,p1))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("DELETE FROM app.mr_archive WHERE id=?",first))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                    VALUES ('00000000-0000-4000-8000-000000000031',456,'synthetic',1,'VACANT',
                            '00000000-0000-4000-8000-000000000032',repeat('a',64),42)
                    """);
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id)
                    VALUES (456,'synthetic',1,'VACANT','00000000-0000-4000-8000-000000000031',42)
                    """);
            assertThat(row.apply(p1)).containsEntry("proposal_state","PATIENT_EVIDENCE_CONFLICT").containsEntry("candidate_archive_id",null);
            int conflict = jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh) VALUES ('124','123') RETURNING id",Integer.class);
            assertThat(row.apply(conflict)).containsEntry("identity_state","CODE_CONFLICT").containsEntry("candidate_archive_id",null);
            assertThat(row.apply(patient)).containsEntry("proposal_state","PATIENT_MULTIPLE_SOURCES").containsEntry("candidate_archive_id",null);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",conflict);
            int missing = jdbc.queryForObject("INSERT INTO app.mr_patient(bah) VALUES ('789') RETURNING id",Integer.class);
            assertThat(row.apply(missing)).containsEntry("resolution_state","NO_MATCH").containsEntry("candidate_archive_id",null);
            int invalid = jdbc.queryForObject("INSERT INTO app.mr_patient(bah) VALUES ('invalid') RETURNING id",Integer.class);
            assertThat(row.apply(invalid)).containsEntry("resolution_state","INVALID_CODE").containsEntry("candidate_archive_id",null);
            jdbc.update("INSERT INTO app.mr_patient(bah) SELECT '123' FROM generate_series(1,51)");
            assertThat(row.apply(patient)).containsEntry("proposal_state","PATIENT_LIMIT_REACHED").containsEntry("candidate_archive_id",null);
            assertThat(jdbc.queryForList("SELECT * FROM app.archive_patient_reconciliation_v1(0,?,2)",(long)p2)).hasSize(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class)).isEqualTo(3L);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForList("SELECT * FROM app.archive_patient_reconciliation_v1(0,100,1001)"))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            var access = org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
            var service = new com.weepwood.imgapi.service.ArchiveReconciliationService(jdbc,access);
            var tx = new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            tx.setReadOnly(true);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.page("PATIENT",null,null,1)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("登录");
            var actor = new com.weepwood.imgapi.common.AuthSession();
            actor.setId(42L);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                var result = tx.execute(t->service.page("PATIENT",null,null,1));
                assertThat(result.rows()).hasSize(1);
                assertThat(result.rows().getFirst()).containsEntry("id",Integer.toString(patient))
                        .containsEntry("proposal_state","PATIENT_LIMIT_REACHED")
                        .containsEntry("peer_count_lower_bound",51)
                        .doesNotContainKeys("bah","sjh","name","idcard","ruyuan");
                assertThat(result.nextCursor()).isEqualTo(Integer.toString(patient));
                org.mockito.Mockito.doThrow(new com.weepwood.imgapi.exception.BusinessException(403,"denied"))
                        .when(access).require(42L,"system:manage","record:manage");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->tx.execute(t->service.page("PATIENT",null,null,1)))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("denied");
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
        } finally {
            dropDatabase(adminUrl, database);
        }
    }

    @Test
    @DisplayName("患者关联证据快照与数据库一对一约束")
    void patientLinkEvidenceVersionAndUniqueReference() throws Exception {
        String adminUrl = postgresqlJdbcUrl();
        String database = "mrr_patient_evidence_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(adminUrl, database);
            assertThat(newFlyway(url).migrate().success).isTrue();
            var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(url, postgresqlUsername(), postgresqlPassword());
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
            long archive = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','456') RETURNING id",Long.class);
            int patient = jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh,name) VALUES ('10000001','000456','Synthetic') RETURNING id",Integer.class);
            String q = "SELECT * FROM app.archive_patient_link_evidence_v1(?)";
            java.util.function.Supplier<java.util.Map<String,Object>> evidence=()->jdbc.queryForMap(q,patient);
            assertThat(jdbc.queryForList(q,Integer.MAX_VALUE)).isEmpty();
            var first=evidence.get();
            assertThat(first).containsEntry("evidence_state","SNAPSHOT_CANDIDATE").containsEntry("candidate_archive_id",archive)
                    .containsOnlyKeys("source_id","candidate_archive_id","evidence_state","evidence_fingerprint","rule_version");
            String fingerprint=(String)first.get("evidence_fingerprint");
            int implicit=jdbc.queryForObject("INSERT INTO app.mr_patient(bah) VALUES ('000456') RETURNING id",Integer.class);
            assertThat(jdbc.queryForMap("SELECT * FROM app.archive_patient_reconciliation_v1(?,?,1)",(long)patient-1,(long)patient))
                    .containsEntry("proposal_state","PATIENT_MULTIPLE_SOURCES").containsEntry("rule_version",2);
            assertThat(evidence.get()).containsEntry("evidence_state","PATIENT_MULTIPLE_SOURCES").containsEntry("evidence_fingerprint",null);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",implicit);
            assertThat(fingerprint).matches("[0-9a-f]{64}");
            assertThat(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_proc p
                      CROSS JOIN LATERAL aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) acl
                      WHERE p.oid='app.archive_patient_link_evidence_v1(integer)'::regprocedure
                        AND acl.grantee=0 AND acl.privilege_type='EXECUTE')
                    """,Boolean.class)).isFalse();
            assertThat(evidence.get()).isEqualTo(first);
            jdbc.update("UPDATE app.mr_patient SET name='Synthetic revised' WHERE id=?",patient);
            assertThat(evidence.get().get("evidence_fingerprint")).isNotEqualTo(fingerprint);
            String revised=(String)evidence.get().get("evidence_fingerprint");
            jdbc.update("UPDATE app.mr_archive SET patient_name='Synthetic archive' WHERE id=?",archive);
            assertThat(evidence.get().get("evidence_fingerprint")).isNotEqualTo(revised);
            String masterVersion=(String)evidence.get().get("evidence_fingerprint");
            int stat=jdbc.queryForObject("INSERT INTO app.mr_statistics(bah,sjh) VALUES ('10000001','456') RETURNING id",Integer.class);
            assertThat(evidence.get()).containsEntry("evidence_state","SNAPSHOT_CANDIDATE");
            assertThat(evidence.get().get("evidence_fingerprint")).isNotEqualTo(masterVersion);
            String statsVersion=(String)evidence.get().get("evidence_fingerprint");
            jdbc.update("UPDATE app.mr_statistics SET patientname='Synthetic statistics' WHERE id=?",stat);
            assertThat(evidence.get().get("evidence_fingerprint")).isNotEqualTo(statsVersion);
            long box=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(sjh,box_no) VALUES ('456','SYNTHETIC') RETURNING id",Long.class);
            LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive_box_record SET bah='10000002' WHERE id=?",box);
            assertThat(evidence.get()).containsEntry("evidence_state","CROSS_SOURCE_CONFLICT").containsEntry("evidence_fingerprint",null);
            jdbc.update("DELETE FROM app.mr_archive_box_record WHERE id=?",box);
            int duplicate=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh) VALUES ('10000001','456') RETURNING id",Integer.class);
            assertThat(evidence.get()).containsEntry("evidence_state","PATIENT_MULTIPLE_SOURCES").containsEntry("evidence_fingerprint",null);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",duplicate);
            String beforeLedger=(String)evidence.get().get("evidence_fingerprint");
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                    VALUES ('00000000-0000-4000-8000-000000000041',456,'synthetic',1,'ALLOCATED',
                            '00000000-0000-4000-8000-000000000042',repeat('a',64),42)
                    """);
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id)
                    VALUES (456,'synthetic',1,'ALLOCATED','00000000-0000-4000-8000-000000000041',42)
                    """);
            assertThat(evidence.get().get("evidence_fingerprint")).isNotEqualTo(beforeLedger);
            String allocated=(String)evidence.get().get("evidence_fingerprint");
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                    VALUES ('00000000-0000-4000-8000-000000000043',456,'synthetic',2,'REVOKED',
                            '00000000-0000-4000-8000-000000000044',repeat('b',64),42)
                    """);
            jdbc.update("""
                    INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
                    VALUES (456,'synthetic',2,'REVOKED','ALLOCATED','00000000-0000-4000-8000-000000000043',42)
                    """);
            assertThat(evidence.get()).containsEntry("evidence_state","SNAPSHOT_CANDIDATE");
            assertThat(evidence.get().get("evidence_fingerprint")).isNotEqualTo(allocated).isNotEqualTo(beforeLedger);
            jdbc.update("INSERT INTO app.mr_statistics(bah,sjh) SELECT '10000001','456' FROM generate_series(1,51)");
            assertThat(evidence.get()).containsEntry("evidence_state","EVIDENCE_LIMIT_REACHED").containsEntry("evidence_fingerprint",null);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            // Test the constraint directly on synthetic rows, independent of candidate checks.
            int other=jdbc.queryForObject("INSERT INTO app.mr_patient(bah) VALUES ('10000001') RETURNING id",Integer.class);
            try (Connection owner=connection(url); Connection competitor=connection(url)) {
                owner.setAutoCommit(false);
                competitor.setAutoCommit(false);
                try (var stmt=owner.prepareStatement("UPDATE app.mr_patient SET archive_id=? WHERE id=?");
                     var rival=competitor.prepareStatement("UPDATE app.mr_patient SET archive_id=? WHERE id=?");
                     var settings=competitor.createStatement()) {
                    stmt.setLong(1,archive); stmt.setInt(2,patient);
                    assertThat(stmt.executeUpdate()).isEqualTo(1);
                    settings.execute("SET LOCAL lock_timeout='250ms'");
                    rival.setLong(1,archive); rival.setInt(2,other);
                    org.assertj.core.api.Assertions.assertThatThrownBy(rival::executeUpdate)
                        .isInstanceOf(SQLException.class)
                        .satisfies(ex -> assertThat(((SQLException)ex).getSQLState()).isEqualTo("55P03"));
                    competitor.rollback();
                    owner.commit();
                    org.assertj.core.api.Assertions.assertThatThrownBy(rival::executeUpdate)
                        .isInstanceOf(SQLException.class)
                        .satisfies(ex -> assertThat(((SQLException)ex).getSQLState()).isEqualTo("23505"));
                    competitor.rollback();
                }
            }
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("UPDATE app.mr_patient SET archive_id=? WHERE id=?",archive,other))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,other)).isNull();
            jdbc.update("UPDATE app.mr_patient SET archive_id=NULL WHERE id=?",patient);
            jdbc.update("UPDATE app.mr_patient SET archive_id=? WHERE id=?",archive,other);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,other)).isEqualTo(archive);
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    @DisplayName("重复正式患者关联使升级失败且原始记录不变")
    void patientUniqueMigrationRefusesExistingDuplicates() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_patient_dup_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url,"20261210100000").migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            Long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
            jdbc.update("INSERT INTO app.mr_patient(bah,archive_id) VALUES ('123',?),('123',?)",archive,archive);
            String before=jdbc.queryForObject("SELECT jsonb_agg(to_jsonb(p) ORDER BY id)::text FROM app.mr_patient p",String.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->newFlyway(url).migrate())
                .isInstanceOf(org.flywaydb.core.api.FlywayException.class);
            assertThat(jdbc.queryForObject("SELECT jsonb_agg(to_jsonb(p) ORDER BY id)::text FROM app.mr_patient p",String.class)).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT to_regclass('app.idx_mr_patient_archive_id')::text",String.class)).isNotNull();
            assertThat(jdbc.queryForObject("SELECT to_regclass('app.ux_mr_patient_archive_id')::text",String.class)).isNull();
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @Test
    void patientExecutionMigrationRollsBackMidScriptAndCanRetry() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_patient_execution_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            var prior=newFlyway(url,"20261210130000");
            assertThat(prior.migrate().success).isTrue();
            try (Connection c=connection(url); Statement sql=c.createStatement()) {
                // Collision late in the actual candidate migration, after ALTER TABLE and CREATE TRIGGER.
                sql.execute("CREATE TABLE app.mrr_patient_execution_attempt (probe text)");
                sql.execute("INSERT INTO app.mrr_patient_execution_attempt VALUES ('synthetic-preserved')");
                String before=singleString(sql,"SELECT jsonb_agg(to_jsonb(h) ORDER BY installed_rank)::text FROM app.flyway_schema_history h");
                String constraints=singleString(sql,"SELECT jsonb_agg(pg_get_constraintdef(oid) ORDER BY conname)::text FROM pg_constraint WHERE conrelid='app.mrr_data_quality_repair_order'::regclass");
                org.assertj.core.api.Assertions.assertThatThrownBy(()->newFlyway(url).migrate())
                        .isInstanceOf(org.flywaydb.core.api.FlywayException.class)
                        .hasMessageContaining("mrr_patient_execution_attempt");
                assertThat(singleString(sql,"SELECT jsonb_agg(to_jsonb(h) ORDER BY installed_rank)::text FROM app.flyway_schema_history h")).isEqualTo(before);
                assertThat(singleString(sql,"SELECT jsonb_agg(pg_get_constraintdef(oid) ORDER BY conname)::text FROM pg_constraint WHERE conrelid='app.mrr_data_quality_repair_order'::regclass")).isEqualTo(constraints);
                assertThat(singleString(sql,"SELECT count(*)::text FROM information_schema.columns WHERE table_schema='app' AND table_name='mrr_data_quality_repair_order' AND column_name='patient_applied_fingerprint'")).isEqualTo("0");
                assertThat(singleString(sql,"SELECT count(*)::text FROM pg_trigger WHERE tgname='mrr_patient_repair_execution_history'")).isEqualTo("0");
                assertThat(singleString(sql,"SELECT probe FROM app.mrr_patient_execution_attempt")).isEqualTo("synthetic-preserved");
                sql.execute("DROP TABLE app.mrr_patient_execution_attempt");
                assertThat(newFlyway(url).migrate().migrationsExecuted).isEqualTo(6);
                assertThat(newFlyway(url).migrate().migrationsExecuted).isZero();
                assertThat(singleString(sql,"SELECT count(*)::text FROM app.mrr_patient_execution_attempt")).isEqualTo("0");
                assertThat(singleString(sql,"SELECT count(*)::text FROM pg_trigger WHERE tgname='mrr_patient_repair_execution_history'")).isEqualTo("1");
            }
        } finally { dropDatabase(adminUrl,database); }
    }

    @Test
    @DisplayName("患者复核材料升级保留旧工单且禁止未绑定申请和篡改证据")
    void patientReviewMaterialMigrationPreservesLegacyAndBindsOrigins() throws Exception {
        String adminUrl=postgresqlJdbcUrl();
        String database="mrr_patient_material_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        createDatabase(adminUrl,database);
        try {
            String url=databaseUrl(adminUrl,database);
            assertThat(newFlyway(url,"20261210120000").migrate().success).isTrue();
            var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgresqlUsername(),postgresqlPassword());
            var jdbc=new org.springframework.jdbc.core.JdbcTemplate(ds);
            String oldInsert="""
                INSERT INTO app.mrr_data_quality_repair_order(target_archive_id,source_fingerprint,target_fingerprint,
                    status,proposed_by,entity_type,entity_id,patient_review_ref,patient_evidence_fingerprint,patient_evidence_rule_version)
                VALUES (999,repeat('a',64),repeat('b',64),'PROPOSED',11,'mr_patient',?, ?,repeat('c',64),1) RETURNING id
                """;
            long legacy=jdbc.queryForObject(oldInsert,Long.class,123,UUID.randomUUID());
            String before=jdbc.queryForObject("SELECT to_jsonb(o)::text FROM app.mrr_data_quality_repair_order o WHERE id=?",String.class,legacy);
            long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('789') RETURNING id",Long.class);
            int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('000789','Synthetic') RETURNING id",Integer.class);
            String pre="SELECT * FROM app.archive_patient_link_evidence_v1(?)";
            var originalSnapshot=jdbc.queryForMap(pre,patient);
            assertThat(originalSnapshot).containsEntry("evidence_state","SNAPSHOT_CANDIDATE");
            assertThat(newFlyway(url).migrate().success).isTrue();
            assertThat(jdbc.queryForMap(pre,patient)).isEqualTo(originalSnapshot);
            String linked="SELECT * FROM app.archive_patient_link_snapshot_v1(?,?)";
            assertThat(jdbc.queryForMap(linked,patient,archive)).containsEntry("evidence_state","LINKED_REVIEW_REQUIRED")
                    .containsEntry("evidence_fingerprint",null);
            jdbc.update("UPDATE app.mr_patient SET archive_id=? WHERE id=?",archive,patient);
            var after=jdbc.queryForMap(linked,patient,archive);
            assertThat(after).containsEntry("evidence_state","LINKED_SNAPSHOT_CANDIDATE").containsEntry("candidate_archive_id",archive);
            assertThat(after.get("evidence_fingerprint")).isNotEqualTo(originalSnapshot.get("evidence_fingerprint"));
            assertThat(jdbc.queryForMap(linked,patient,archive)).isEqualTo(after);
            assertThat(jdbc.queryForMap(pre,patient)).containsEntry("evidence_fingerprint",null);
            assertThat(jdbc.queryForMap(linked,patient,archive+1)).containsEntry("evidence_fingerprint",null);
            jdbc.update("UPDATE app.mr_archive SET patient_name='Synthetic revised' WHERE id=?",archive);
            assertThat(jdbc.queryForMap(linked,patient,archive).get("evidence_fingerprint")).isNotEqualTo(after.get("evidence_fingerprint"));
            jdbc.update("INSERT INTO app.mr_patient(bah) VALUES ('789')");
            assertThat(jdbc.queryForMap(linked,patient,archive)).containsEntry("evidence_state","LINKED_REVIEW_REQUIRED")
                    .containsEntry("evidence_fingerprint",null);
            assertThat(jdbc.queryForObject("SELECT (to_jsonb(o)-ARRAY['patient_material_ref','patient_applied_fingerprint'])::text FROM app.mrr_data_quality_repair_order o WHERE id=?",String.class,legacy)).isEqualTo(before);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForObject(oldInsert,Long.class,124,UUID.randomUUID()))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_data_quality_repair_order SET status='APPROVED',approved_by=12,approved_at=clock_timestamp() WHERE id=?",legacy))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.update("UPDATE app.mrr_data_quality_repair_order SET status='CANCELLED' WHERE id=?",legacy)).isEqualTo(1);
            var material=UUID.randomUUID();
            jdbc.update("""
                INSERT INTO app.mrr_patient_review_material(id,patient_id,target_archive_id,evidence_fingerprint,
                    evidence_rule_version,artifact_ref,artifact_sha256,attested_by)
                VALUES (?,123,999,repeat('c',64),1,?,repeat('d',64),11)
                """,material,UUID.randomUUID());
            String boundInsert="""
                INSERT INTO app.mrr_data_quality_repair_order(target_archive_id,source_fingerprint,target_fingerprint,
                    status,proposed_by,entity_type,entity_id,patient_review_ref,patient_evidence_fingerprint,
                    patient_evidence_rule_version,patient_material_ref)
                VALUES (?,repeat('a',64),repeat('b',64),'PROPOSED',?,'mr_patient',?,?,?,1,?) RETURNING id
                """;
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForObject(boundInsert,Long.class,999L,12L,123L,material,"c".repeat(64),material))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForObject(boundInsert,Long.class,1000L,11L,123L,material,"c".repeat(64),material))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.queryForObject(boundInsert,Long.class,999L,11L,123L,material,"f".repeat(64),material))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            long order=jdbc.queryForObject(boundInsert,Long.class,999L,11L,123L,material,"c".repeat(64),material);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_data_quality_repair_order SET patient_material_ref=NULL WHERE id=?",order))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_patient_review_material SET artifact_sha256=repeat('e',64) WHERE id=?",material))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            jdbc.update("INSERT INTO app.mrr_patient_review_revocation(material_id,revoked_by) VALUES (?,13)",material);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("DELETE FROM app.mrr_patient_review_revocation WHERE material_id=?",material))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_patient_review_revocation WHERE material_id=?",Long.class,material)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT status FROM app.mrr_data_quality_repair_order WHERE id=?",String.class,order)).isEqualTo("PROPOSED");
        } finally {
            dropDatabase(adminUrl,database);
        }
    }

    @ParameterizedTest(name = "staged={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("旧正式基线升级，保留原有业务数据及迁移校验信息")
    void upgradesPopulatedPreviousBaselinesWithoutReinterpretingHistory(boolean staged) throws Exception {
        String sourceUrl = postgresqlJdbcUrl();
        String adminUrl = databaseUrl(sourceUrl, databaseName(sourceUrl));
        String database = "mrr_flyway_upgrade_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(sourceUrl, database);
            var previous = newFlyway(url, "20261123170000");
            assertThat(previous.migrate().success).isTrue();
            try (Connection connection = connection(url); Statement sql = connection.createStatement()) {
                createLegacyProbeData(sql);
                var before = upgradeSnapshot(sql, false);
                var oldChecksums = migrationSnapshot(sql, "20261123170000");

                String preservedVersion = "20261123170000";
                String preservedChecksums = oldChecksums;
                if (staged) {
                    var intermediate = newFlyway(url, "20261125112000");
                    assertThat(intermediate.migrate().migrationsExecuted).isEqualTo(9);
                    assertThat(upgradeSnapshot(sql, false)).isEqualTo(before);
                    assertThat(migrationSnapshot(sql, preservedVersion)).isEqualTo(oldChecksums);
                    preservedVersion = "20261125112000";
                    preservedChecksums = migrationSnapshot(sql, preservedVersion);
                }

                var latest = newFlyway(url);
                var pending = latest.info().pending();
                assertThat(pending).extracting(info -> info.getVersion().getVersion())
                        .contains("20261204010000", "20261204020000", "20261204030000", "20261204040000",
                                "20261204050000", "20261204060000", "20261204070000", "20261204080000");
                assertThat(latest.migrate().migrationsExecuted).isEqualTo(pending.length);
                assertThat(latest.info().pending()).isEmpty();
                assertThat(upgradeSnapshot(sql, true)).isEqualTo(before);
                assertLegacyMigrationDefaults(sql);
                assertThat(migrationSnapshot(sql, preservedVersion)).isEqualTo(preservedChecksums);
                assertThat(singleString(sql, "SELECT count(*) FROM app.mrr_data_quality_run WHERE triggered_by='synthetic-upgrade' AND NOT task_managed AND deadline_at IS NULL")).isEqualTo("3");
                assertThat(singleString(sql, "SELECT count(*) FROM app.mr_scan WHERE bah='7000011' AND migration_status='migrating' AND migration_claim_id IS NULL")).isEqualTo("1");
                assertThat(singleString(sql, "SELECT count(*) FROM app.medical_audit_event")).isEqualTo("0");
                assertThat(singleString(sql, "SELECT count(*) FROM app.mr_security_change_audit WHERE event_type='SYSTEM_SEED_DISABLED' AND actor_user_id IS NULL")).isEqualTo("4");
                sql.executeUpdate("INSERT INTO app.mr_security_change_audit(event_type,actor_user_id,target_user_id) VALUES ('USER_DISABLED',101,102)");
                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    sql.executeUpdate("INSERT INTO app.mr_security_change_audit(event_type,actor_user_id,target_user_id) VALUES ('USER_DISABLED',NULL,102)"))
                    .isInstanceOf(SQLException.class)
                    .satisfies(error -> assertThat(((SQLException) error).getSQLState()).isEqualTo("23514"));

                // Old observations do not consume the new managed slot; the new slot rejects a second active run.
                sql.executeUpdate("INSERT INTO app.mrr_data_quality_run(status,triggered_by,task_managed,deadline_at) VALUES ('PENDING','synthetic-new',true,CURRENT_TIMESTAMP + interval '1 minute')");
                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    sql.executeUpdate("INSERT INTO app.mrr_data_quality_run(status,triggered_by,task_managed,deadline_at) VALUES ('RUNNING','synthetic-new',true,CURRENT_TIMESTAMP + interval '1 minute')"))
                    .isInstanceOf(SQLException.class)
                    .satisfies(error -> assertThat(((SQLException) error).getSQLState()).isEqualTo("23505"));
                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    sql.executeUpdate("INSERT INTO app.mrr_data_quality_run(status,triggered_by,task_managed) VALUES ('SUCCESS','synthetic-new',true)"))
                    .isInstanceOf(SQLException.class)
                    .satisfies(error -> assertThat(((SQLException) error).getSQLState()).isEqualTo("23514"));
                assertThat(newFlyway(url).migrate().migrationsExecuted).isZero();
                assertThat(singleString(sql, "SELECT count(*) FROM app.mr_security_change_audit WHERE event_type='USER_DISABLED' AND actor_user_id=101 AND target_user_id=102")).isEqualTo("1");
                assertThat(upgradeSnapshot(sql, true)).isEqualTo(before);
                System.out.println("MRR_UPGRADE staged=" + staged + " preserved eight business snapshots and prior migration metadata; active slot and deadline enforced");
            }
        } finally {
            dropDatabase(adminUrl, database);
        }
    }

    @Test
    @DisplayName("从 OSS 执行围栏升级至医疗审计缺口基线，保留既有数据与迁移校验和")
    void upgradesExportFenceThroughMedicalAuditGap() throws Exception {
        String source = postgresqlJdbcUrl();
        String admin = databaseUrl(source, databaseName(source));
        String database = "mrr_fence_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(admin, database);
        try {
            String url = databaseUrl(source, database);
            String previous = "20261204080000";
            String expected = "20261211120000";
            assertThat(newFlyway(url, previous).migrate().success).isTrue();
            createProbeData(url);
            try (Connection connection = connection(url); Statement sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO app.mr_archive(bah,sjh) VALUES ('7000011','7000012')");
                sql.executeUpdate("INSERT INTO app.mr_scan(bah,sjh,filename,pages,uploadflag,folder) "
                        + "VALUES ('7000011','7000012','synthetic.png',1,1,'synthetic')");
                String linked = "SELECT to_jsonb(s)::text || to_jsonb(a)::text "
                        + "FROM app.mr_scan s JOIN app.mr_archive a ON a.id=s.archive_id WHERE s.bah='7000011'";
                String before = singleString(sql, linked);
                assertThat(before).contains("synthetic.png");
                String checksums = migrationSnapshot(sql, previous);
                var target = newFlyway(url, expected);
                assertThat(target.migrate().migrationsExecuted).isEqualTo(21);
                assertThat(target.info().current().getVersion().getVersion()).isEqualTo(expected);
                assertThat(singleString(sql, "SELECT count(*) FROM app.medical_audit_gap")).isEqualTo("0");
                assertThat(newFlyway(url, expected).migrate().migrationsExecuted).isZero();
                assertThat(migrationSnapshot(sql, previous)).isEqualTo(checksums);
                assertThat(singleString(sql, linked)).isEqualTo(before);
                assertProbeDataPreserved(url);
            }
        } finally {
            dropDatabase(admin, database);
        }
    }

    @Test
    @DisplayName("从 v1.2.0 正式迁移基线升级 OSS 与上架号登记迁移并保留业务事实")
    void upgradesExactV120ReleaseBaseline() throws Exception {
        String sourceUrl = postgresqlJdbcUrl();
        String adminUrl = databaseUrl(sourceUrl, databaseName(sourceUrl));
        String database = "mrr_v120_upgrade_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(adminUrl, database);
        try {
            String url = databaseUrl(sourceUrl, database);
            String version = "20261203020000";
            assertThat(newFlyway(url, version).migrate().success).isTrue();
            createProbeData(url);
            try (Connection connection = connection(url); Statement sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO app.mr_archive(bah,sjh) VALUES ('7000011','7000012')");
                sql.executeUpdate("INSERT INTO app.mr_scan(bah,sjh,filename,pages,uploadflag,folder,migration_status) VALUES ('7000011','7000012','synthetic.png',1,1,'synthetic','migrating')");
                sql.executeUpdate("INSERT INTO app.migration_job(status,mode,total_count,processed_count) VALUES ('running','folder',10,3)");
                String archive = singleString(sql, "SELECT to_jsonb(t)::text FROM app.mr_archive t WHERE bah='7000011'");
                String scan = singleString(sql, "SELECT to_jsonb(t)::text FROM app.mr_scan t WHERE bah='7000011'");
                String checksums = migrationSnapshot(sql, version);
                var latest = newFlyway(url);
                assertThat(latest.info().pending()).extracting(info -> info.getVersion().getVersion())
                        .containsExactly("20261204010000", "20261204020000", "20261204030000",
                                "20261204040000", "20261204050000", "20261204060000",
                                "20261204070000", "20261204080000", "20261209190000", "20261209200000", "20261209210000", "20261209220000", "20261209230000", "20261210000000", "20261210010000", "20261210020000", "20261210030000", "20261210040000", "20261210050000", "20261210060000", "20261210070000", "20261210080000", "20261210090000", "20261210100000", "20261210110000", "20261210120000", "20261210130000", "20261210140000", "20261211120000", "20261230150000", "20261230151000", "20261230222000", "20261231020000");
                assertThat(latest.migrate().migrationsExecuted).isEqualTo(33);
                assertThat(singleString(sql, "SELECT count(*) FROM app.mrr_shelf_registration_event")).isEqualTo("0");
                assertThat(singleString(sql, "SELECT count(*) FROM app.v_mrr_shelf_registration_current")).isEqualTo("0");
                assertThat(migrationSnapshot(sql, version)).isEqualTo(checksums);
                assertThat(singleString(sql, "SELECT to_jsonb(t)::text FROM app.mr_archive t WHERE bah='7000011'")).isEqualTo(archive);
                assertThat(singleString(sql, "SELECT to_jsonb(t)::text FROM app.mr_scan t WHERE bah='7000011'")).isEqualTo(scan);
                assertLegacyMigrationDefaults(sql);
                assertThat(latest.info().pending()).isEmpty();
                assertThat(newFlyway(url).migrate().migrationsExecuted).isZero();
                assertProbeDataPreserved(url);
            }
        } finally {
            dropDatabase(adminUrl, database);
        }
    }

    static void createLegacyProbeData(Statement sql) throws SQLException {
        sql.executeUpdate("INSERT INTO app.mr_archive(bah,sjh) VALUES ('7000011','7000012')");
        sql.executeUpdate("INSERT INTO app.mr_scan(bah,sjh,filename,pages,uploadflag,folder,migration_status) VALUES ('7000011','7000012','synthetic.png',1,1,'synthetic','migrating')");
        sql.executeUpdate("INSERT INTO app.mr_patient(bah,name,department) VALUES ('7000011','synthetic','synthetic')");
        sql.executeUpdate("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('RUNNING','synthetic-upgrade'),('RUNNING','synthetic-upgrade'),('SUCCESS','synthetic-upgrade')");
        sql.executeUpdate("INSERT INTO app.mrr_data_quality_check_result(run_id,check_code,check_name,severity,issue_count) SELECT id,'synthetic','synthetic','WARNING',1 FROM app.mrr_data_quality_run WHERE status='SUCCESS' AND triggered_by='synthetic-upgrade'");
        sql.executeUpdate("INSERT INTO app.migration_job(status,mode,total_count,processed_count) VALUES ('running','folder',10,3)");
        sql.executeUpdate("INSERT INTO app.access_log(request_id,username,method,request_uri,access_time,response_status) VALUES ('synthetic-upgrade','synthetic','GET','/synthetic',CURRENT_TIMESTAMP,'200')");
        sql.executeUpdate("INSERT INTO app.token_revocation(token_hash,expires_at) VALUES (repeat('a',64),CURRENT_TIMESTAMP + interval '1 day')");
    }

    static java.util.Map<String, String> upgradeSnapshot(Statement sql, boolean latest) throws SQLException {
        var snapshot = new java.util.LinkedHashMap<String, String>();
        for (String table : java.util.List.of("mr_archive", "mr_scan", "mr_patient", "mrr_data_quality_run",
                "mrr_data_quality_check_result", "migration_job", "access_log", "token_revocation")) {
            String row = "to_jsonb(t)";
            String filter = "";
            if ("mrr_data_quality_run".equals(table)) {
                filter = " WHERE triggered_by='synthetic-upgrade'";
                if (latest) row += " - ARRAY['task_managed','deadline_at','claimed_at','requested_by','cancelled_by']";
            }
            if (latest && "mr_scan".equals(table)) row += " - 'migration_claim_id'";
            if (latest && "mr_patient".equals(table)) {
                assertThat(singleString(sql, "SELECT count(*) FROM app.mr_patient WHERE archive_id IS NOT NULL OR sjh IS NOT NULL")).isEqualTo("0");
                row += " - ARRAY['archive_id','sjh']";
            }
            if (latest && "migration_job".equals(table)) row += " - ARRAY[" +
                    "'migration_unit','archive_plan','min_sjh','max_sjh','current_archive_sjh'," +
                    "'current_archive_total','current_archive_migrated','processed_images','failed_images'," +
                    "'pause_requested','pause_reason','retry_round','next_retry_at','active_processing_ms'," +
                    "'processed_bytes','max_images_per_second','observed_attempts','source_read_nanos'," +
                    "'source_bytes','object_check_nanos','put_nanos','put_requested_bytes','put_confirmed_bytes'," +
                    "'reused_bytes','database_nanos','rate_wait_nanos','image_concurrency']";
            snapshot.put(table, singleString(sql, "SELECT COALESCE(jsonb_agg(" + row + " ORDER BY (" + row + ")::text),'[]'::jsonb)::text FROM app." + table + " t" + filter));
        }
        return snapshot;
    }

    private static void assertLegacyMigrationDefaults(Statement sql) throws SQLException {
        assertThat(singleString(sql, """
                SELECT count(*) FROM app.migration_job
                WHERE status='running' AND mode='folder' AND total_count=10 AND processed_count=3
                  AND migration_unit='scan' AND NOT pause_requested AND retry_round=0
                  AND active_processing_ms=0 AND processed_bytes=0 AND max_images_per_second=0
                  AND image_concurrency=1
                  AND archive_plan IS NULL AND min_sjh IS NULL AND max_sjh IS NULL
                  AND current_archive_sjh IS NULL AND current_archive_total IS NULL
                  AND current_archive_migrated IS NULL AND processed_images IS NULL AND failed_images IS NULL
                  AND pause_reason IS NULL AND next_retry_at IS NULL
                  AND observed_attempts IS NULL AND source_read_nanos IS NULL AND source_bytes IS NULL
                  AND object_check_nanos IS NULL AND put_nanos IS NULL AND put_requested_bytes IS NULL
                  AND put_confirmed_bytes IS NULL AND reused_bytes IS NULL AND database_nanos IS NULL
                  AND rate_wait_nanos IS NULL
                """)).isEqualTo("1");
        assertThat(singleString(sql, "SELECT count(*) FROM app.migration_archive_record")).isEqualTo("0");
        assertThat(singleString(sql, "SELECT count(*) FROM app.migration_execution_fence")).isEqualTo("0");
    }

    static String migrationSnapshot(Statement sql, String version) throws SQLException {
        return singleString(sql, "SELECT jsonb_agg(jsonb_build_array(installed_rank,version,script,checksum,success) ORDER BY installed_rank)::text FROM app.flyway_schema_history WHERE version <= '" + version + "'");
    }

    static Flyway newFlyway(String jdbcUrl) {
        return newFlyway(jdbcUrl, null);
    }

    static Flyway newFlyway(String jdbcUrl, String target) {
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(jdbcUrl, postgresqlUsername(), postgresqlPassword())
                .locations("classpath:db/migration", "classpath:db/callback")
                .schemas("app")
                .defaultSchema("app")
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .validateMigrationNaming(true)
                .outOfOrder(false);
        if (target != null) configuration.target(MigrationVersion.fromVersion(target));
        configuration.getConfigurationExtension(PostgreSQLConfigurationExtension.class)
                .setTransactionalLock(false);
        return configuration.load();
    }

    private static void assertCoreSchemaAndTables(String jdbcUrl) throws SQLException {
        try (Connection connection = connection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            assertThat(singleString(statement, "SELECT to_regnamespace('app')::text"))
                    .isEqualTo("app");
            assertThat(singleString(statement, "SELECT to_regclass('app.flyway_schema_history')::text"))
                    .isEqualTo("app.flyway_schema_history");
            assertThat(singleString(statement, "SELECT to_regclass('app.mr_scan')::text"))
                    .isEqualTo("app.mr_scan");
            assertThat(singleString(statement, "SELECT to_regclass('app.mr_archive')::text"))
                    .isEqualTo("app.mr_archive");
            assertThat(singleString(statement, "SELECT to_regclass('app.mr_security_change_audit')::text"))
                    .isEqualTo("app.mr_security_change_audit");
            assertRuntimeLogJournalDropped(statement);
        }
    }

    /**
     * ADR-0008：journal 三表应已删除，而错误中心投影防重的收据表必须保留。
     *
     * <p>用 {@code to_regclass} 断言：表存在时返回带 schema 的名字，不存在时返回 NULL，
     * 两种结果都能精确区分。</p>
     */
    private static void assertRuntimeLogJournalDropped(Statement statement) throws SQLException {
        assertThat((Object) singleString(statement, "SELECT to_regclass('app.runtime_log_event')::text")).isNull();
        assertThat((Object) singleString(statement, "SELECT to_regclass('app.runtime_log_source')::text")).isNull();
        assertThat((Object) singleString(statement, "SELECT to_regclass('app.runtime_log_capacity_sample')::text")).isNull();
        assertThat(singleString(statement, "SELECT to_regclass('app.runtime_error_projection_receipt')::text"))
                .isEqualTo("app.runtime_error_projection_receipt");
    }

    private static void createProbeData(String jdbcUrl) throws SQLException {
        try (Connection connection = connection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE app.flyway_repeat_probe (id integer PRIMARY KEY, value text NOT NULL)");
            statement.executeUpdate("INSERT INTO app.flyway_repeat_probe (id, value) VALUES (1, 'preserved')");
        }
    }

    private static void assertProbeDataPreserved(String jdbcUrl) throws SQLException {
        try (Connection connection = connection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            assertThat(singleString(
                    statement,
                    "SELECT value FROM app.flyway_repeat_probe WHERE id = 1"
            )).isEqualTo("preserved");
        }
    }

    static void createDatabase(String adminUrl, String databaseName) throws SQLException {
        try (Connection connection = connection(adminUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + quoteIdentifier(databaseName));
        }
    }

    static void dropDatabase(String adminUrl, String databaseName) throws SQLException {
        try (Connection connection = connection(adminUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + quoteIdentifier(databaseName) + " WITH (FORCE)");
        }
    }

    static Connection connection(String jdbcUrl) throws SQLException {
        return DriverManager.getConnection(jdbcUrl, postgresqlUsername(), postgresqlPassword());
    }

    private static String singleString(Statement statement, String sql) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    static String databaseName(String jdbcUrl) {
        URI uri = postgresUri(jdbcUrl);
        String path = uri.getPath();
        if (path == null || path.length() <= 1) {
            throw new IllegalArgumentException("PostgreSQL JDBC URL does not contain a database name: " + jdbcUrl);
        }
        return path.substring(1);
    }

    static String databaseUrl(String jdbcUrl, String databaseName) {
        URI uri = postgresUri(jdbcUrl);
        return "jdbc:postgresql://" + uri.getRawAuthority() + "/" + databaseName;
    }

    static URI postgresUri(String jdbcUrl) {
        if (!jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new IllegalArgumentException("Unsupported PostgreSQL JDBC URL: " + jdbcUrl);
        }
        return URI.create(jdbcUrl.substring("jdbc:".length()));
    }

    private static String quoteIdentifier(String value) {
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    @Test
    void dateUpgradePreservesResultsAndExistingIndexInParallelQueries() throws Exception {
        String source = postgresqlJdbcUrl();
        String admin = databaseUrl(source, databaseName(source));
        String name = "mrr_dates_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(admin, name);
        try {
            String url = databaseUrl(source, name);
            newFlyway(url, "20261211120000").migrate();
            try (Connection conn = connection(url); Statement sql = conn.createStatement()) {
                sql.execute("set max_parallel_workers_per_gather=0");
                sql.execute("""
                        create table app.test_date_equivalence as
                        select d, app.try_parse_date(d) as old_value from (
                            select y || '-' || m || '/' || day as d
                            from unnest(array['0000','0001','0100','1582','1900','2000','2024','2100','9999']) y
                            cross join generate_series(0,13) m cross join generate_series(0,32) day
                            union all select to_char(date '1999-01-01' + n, 'YYYY-MM-DD') from generate_series(0,10000) n
                            union all select unnest(array[null,'','bad','2025-02-29','2024/02/29','2024-00-20',
                                '2000-02-29','1900-02-29',' 2024/2-3 ', '2024.01.01','2024-1-01 10:30','0000-01-01'])
                        ) inputs
                        """);
                sql.execute("""
                        create index idx_stats_calendar_page on app.mr_statistics
                        (app.try_parse_date(replace(date, '.', '-')) desc,bah,id) include(date)
                        """);
                String oid = singleString(sql, "select 'app.idx_stats_calendar_page'::regclass::oid::text");
                String old = migrationSnapshot(sql, "20261211120000");
                var middle = newFlyway(url, "20261230151000");
                assertThat(middle.migrate().migrationsExecuted).isEqualTo(2);
                assertThat(migrationSnapshot(sql, "20261211120000")).isEqualTo(old);
                String current = migrationSnapshot(sql, "20261230151000");
                assertThat(newFlyway(url).migrate().migrationsExecuted).isEqualTo(2);
                assertThat(migrationSnapshot(sql, "20261230151000")).isEqualTo(current);
                assertThat(newFlyway(url).migrate().migrationsExecuted).isZero();
                assertThat(singleString(sql,"select 'app.idx_stats_calendar_page'::regclass::oid::text")).isEqualTo(oid);
                sql.execute("reset max_parallel_workers_per_gather");
                sql.execute("set debug_parallel_query=on");
                sql.execute("set min_parallel_table_scan_size=0");
                sql.execute("set parallel_setup_cost=0");
                sql.execute("set parallel_tuple_cost=0");
                String comparison = "select count(*) from app.test_date_equivalence where app.try_parse_date(d) is distinct from old_value";
                assertThat(singleString(sql, comparison)).isEqualTo("0");
                assertThat(singleString(sql, "select proparallel::text from pg_proc where oid='app.try_parse_date(text)'::regprocedure"))
                        .isEqualTo("s");
            }
        } finally {
            dropDatabase(admin, name);
        }
    }

    @Test
    void interruptedConcurrentBuildLeavesEvidenceAndCanBeRebuiltBeforeUpgrade() throws Exception {
        String source = postgresqlJdbcUrl();
        String admin = databaseUrl(source, databaseName(source));
        String name = "mrr_interrupted_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(admin, name);
        try {
            String url = databaseUrl(source, name);
            newFlyway(url, "20261230150000").migrate();
            try (Connection blocker = connection(url); Statement sql = blocker.createStatement();
                 Connection worker = connection(url); Statement build = worker.createStatement();
                 var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
                String history = migrationSnapshot(sql, "20261230150000");
                String pid = singleString(build, "select pg_backend_pid()");
                blocker.setAutoCommit(false);
                sql.execute("lock table app.mr_statistics in row exclusive mode");
                build.setQueryTimeout(15);
                // Interrupt this fixture's own pre-built index, never cancel a session by name.
                var future = executor.submit(() -> {
                    try {
                        build.execute("""
                            CREATE INDEX CONCURRENTLY idx_stats_calendar_page ON app.mr_statistics
                            (app.try_parse_date(replace(date, '.', '-')) DESC, bah, id) INCLUDE (date)
                            """);
                        return "completed";
                    } catch (SQLException ex) {
                        return ex.getSQLState();
                    }
                });
                try {
                    String waiting = "select exists(select from pg_stat_progress_create_index where pid=" + pid
                            + " and relid='app.mr_statistics'::regclass and phase='waiting for writers before build')";
                    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(8))
                            .until(() -> {
                                sql.execute("select pg_stat_clear_snapshot()");
                                return "t".equals(singleString(sql, waiting));
                            });
                    build.cancel();
                    assertThat(future.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("57014");
                } finally {
                    blocker.rollback();
                    blocker.setAutoCommit(true);
                }
                String valid = "select indisvalid and indisready and indislive from pg_index "
                        + "where indexrelid='app.idx_stats_calendar_page'::regclass";
                assertThat(singleString(sql, valid)).isEqualTo("f");
                assertThat(migrationSnapshot(sql, "20261230150000")).isEqualTo(history);
                // Rebuild only the exact object just created in our disposable database.
                sql.execute("reindex index app.idx_stats_calendar_page");
                assertThat(singleString(sql, valid)).isEqualTo("t");
                var flyway = newFlyway(url);
                assertThat(flyway.migrate().success).isTrue();
                flyway.validate();
                assertThat(flyway.info().pending()).isEmpty();
                assertThat(migrationSnapshot(sql, "20261230150000")).isEqualTo(history);
                assertThat(singleString(sql, """
                        select count(*) from pg_index i join pg_class c on c.oid=i.indexrelid
                        where c.relnamespace='app'::regnamespace and not (i.indisready and i.indisvalid and i.indislive)
                        """)).isEqualTo("0");
            }
        } finally {
            dropDatabase(admin, name);
        }
    }

    @Test
    void upgradeRetainsLegacyConflictsButRejectsNewOnesWithoutPartialWrites() throws Exception {
        String source = postgresqlJdbcUrl();
        String admin = databaseUrl(source, databaseName(source));
        String name = "mrr_guard_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(admin, name);
        try {
            String url = databaseUrl(source, name);
            newFlyway(url, "20261230222000").migrate();
            try (Connection conn = connection(url); Statement sql = conn.createStatement()) {
                sql.execute("insert into app.mr_archive(bah,sjh) values ('16100001','710121'),('16100002','710122')");
                sql.execute("insert into app.mr_scan(bah,sjh,uploadflag) values ('16100001','00710121',1)");
                sql.execute("insert into app.mr_statistics(bah,sjh) values ('16100003','710122')");
                assertThat(singleString(sql, "select count(*) from app.mr_archive where app.numeric_code_key(sjh)='710121'"))
                        .isEqualTo("2");
                assertThat(singleString(sql, "select bah from app.mr_archive where sjh='710122'")).isEqualTo("16100003");
                sql.execute("""
                        insert into app.medical_audit_event(event_id,correlation_id,request_id,phase,
                            actor_id,method,route,observed_at,observation)
                        values ('fixture-event','fixture-correlation','fixture-request','INTENT',
                            1,'POST','/synthetic',current_timestamp,'ADMITTED')
                        """);
                String snapshot = """
                        select jsonb_build_array(
                            (select jsonb_agg(a order by a.id) from app.mr_archive a),
                            (select jsonb_agg(s order by s.id) from app.mr_scan s),
                            (select jsonb_agg(b order by b.id) from app.mr_archive_box_record b),
                            (select jsonb_agg(t order by t.id) from app.mr_statistics t),
                            (select jsonb_agg(to_jsonb(e) order by to_jsonb(e)) from app.medical_audit_event e)
                        )::text
                        """;
                String before = singleString(sql, snapshot);
                assertThat(newFlyway(url).migrate().success).isTrue();
                assertThat(singleString(sql, snapshot)).isEqualTo(before);
                for (String write : java.util.List.of(
                        "insert into app.mr_scan(bah,sjh,uploadflag) values ('16100001','0710121',1)",
                        "insert into app.mr_archive_box_record(bah,sjh,box_no) values ('16100001','710121','SYN')",
                        "insert into app.mr_statistics(bah,sjh) values ('16100002','710122')")) {
                    assertThatThrownBy(() -> sql.execute(write)).isInstanceOfSatisfying(SQLException.class,
                            e -> assertThat(e.getSQLState()).isEqualTo("23M01"));
                    assertThat(singleString(sql, snapshot)).isEqualTo(before);
                }
                assertThat(newFlyway(url).migrate().migrationsExecuted).isZero();
            }
        } finally {
            dropDatabase(admin, name);
        }
    }

    @Test
    void pageIndexMigrationStopsBeforeReusingAnUnrelatedIndex() throws Exception {
        String source = postgresqlJdbcUrl();
        String admin = databaseUrl(source, databaseName(source));
        String name = "mrr_idx_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createDatabase(admin, name);
        try {
            String url = databaseUrl(source, name);
            newFlyway(url, "20261230150000").migrate();
            try (Connection conn = connection(url); Statement sql = conn.createStatement()) {
                sql.execute("create index idx_box_updated_cursor on app.mr_archive_box_record(id)");
                assertThatThrownBy(() -> newFlyway(url).migrate())
                        .isInstanceOf(org.flywaydb.core.api.FlywayException.class)
                        .hasStackTraceContaining("Conflicting or invalid page index: app.idx_box_updated_cursor");
                assertThat(singleString(sql, "select to_regclass('app.idx_stats_calendar_page') is null")).isEqualTo("t");
            }
        } finally {
            dropDatabase(admin, name);
        }
    }
}
