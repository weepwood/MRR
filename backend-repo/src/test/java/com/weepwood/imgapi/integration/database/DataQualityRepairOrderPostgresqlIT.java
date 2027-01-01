package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.DataQualityRepairOrderService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.MaintenanceModeService;
import com.weepwood.imgapi.service.impl.DataQualityServiceImpl;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DataQualityRepairOrderPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Test
    void cancellationAndReplayPreserveTheOnlyCommittedTransition() {
        var service = service(true);
        var order = service.propose(fixture(),11);
        long id = order.id();
        assertThatThrownBy(() -> service.cancel(id,12)).hasMessageContaining("提交人");
        service.approve(id,12);
        assertThatThrownBy(() -> service.apply(id,11)).hasMessageContaining("审批人");
        assertThatThrownBy(() -> service.verify(id,12)).hasMessageContaining("状态");
        assertThatThrownBy(() -> service.cancel(id,13)).hasMessageContaining("提交人");
        assertThat(service.cancel(id,11).status()).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> service.cancel(id,11)).hasMessageContaining("不可取消");
        assertThatThrownBy(() -> service.apply(id,12)).hasMessageContaining("状态");
        assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action)
                .containsExactly("PROPOSED","APPROVED","CANCELLED");
        assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::actorId)
                .containsExactly(11L,12L,11L);
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,order.scanId())).isNull();
    }

    @Test
    void approvalRechecksImplicitShelfAgainstNewExplicitClaim() {
        var service = service(true);
        var order = service.propose(fixture(), 11L);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000045','07654321')");
        assertThatThrownBy(() -> service.approve(order.id(),12L)).hasMessageContaining("候选主档");
        assertThat(service.get(order.id()).status()).isEqualTo("PROPOSED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,order.scanId())).isNull();
    }

    @Test
    void approvalRequiresSeparateActorAndRechecksCurrentCandidate() {
        long issue = fixture();
        var service = service(true);
        long order = service.propose(issue, 11L).id();
        assertThatThrownBy(() -> service.approve(order, 11L)).hasMessageContaining("不同");
        assertThat(service.approve(order, 12L).status()).isEqualTo("APPROVED");
        assertThat(service.get(order).approvedBy()).isEqualTo(12L);
        assertThat(service.list(null, issue, null, 12L).compensationHints())
                .containsEntry(Long.toString(order), "RELINK");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_repair_event WHERE order_id=?", Long.class, order)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE bah='7654321' AND archive_id IS NULL", Long.class)).isEqualTo(1L);
    }

    @Test
    void staleSourceCannotBeApprovedAndDisabledCannotPropose() {
        long issue = fixture();
        assertThatThrownBy(() -> service(false).propose(issue, 11L)).hasMessageContaining("关闭");
        var service = service(true);
        long order = service.propose(issue, 11L).id();
        jdbc.update("UPDATE app.mr_scan SET filename='changed.synthetic' WHERE bah='7654321'");
        assertThatThrownBy(() -> service.approve(order, 12L)).hasMessageContaining("变化");
        assertThat(service.get(order).status()).isEqualTo("PROPOSED");
    }

    @Test
    void applyVerifyAndCompensationRespectExistingTrigger() {
        var service = service(true);
        long order = service.propose(fixture(), 11L).id();
        assertThatThrownBy(() -> service.apply(order, 11L)).hasMessageContaining("状态");
        var approved = service.approve(order, 12L);
        assertThatThrownBy(() -> service.apply(order, 11L)).hasMessageContaining("审批人");
        assertThat(service.apply(order, 12L).status()).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?", Long.class, approved.scanId())).isEqualTo(approved.targetArchiveId());
        assertThat(service.verify(order, 13L).status()).isEqualTo("VERIFIED");
        assertThatThrownBy(() -> service.compensate(order, 12L)).hasMessageContaining("重新关联");
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah) VALUES ('7654321')");
        assertThat(service.list(null, null, null, 12L).compensationHints())
                .containsEntry(Long.toString(order), "CONDITIONAL");
        assertThat(service.compensate(order, 12L).status()).isEqualTo("COMPENSATED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?", Long.class, approved.scanId())).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_repair_event WHERE order_id=?", Long.class, order)).isEqualTo(5L);
    }

    @Test
    void previewRechecksExplicitShelfAndDoesNotAuthorizeAnOutdatedApproval() {
        long issue = fixture();
        var service = service(true);
        var order = service.approve(service.propose(issue, 11L).id(), 12L);
        LegacyArchiveRows.update(jdbc, "UPDATE app.mr_scan SET sjh='07654321' WHERE id=?", order.scanId());
        assertThat(service.list(null, issue, null, 12L).compensationHints())
                .containsEntry(Long.toString(order.id()), "SHELF");
        assertThatThrownBy(() -> service.apply(order.id(), 12L)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        assertThat(service.get(order.id()).status()).isEqualTo("APPROVED");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"throw", "audit", "status"})
    void failedAuditRollsBackMedicalLinkAndOrderTogether(String failure) {
        var service = service(true);
        var order = service.approve(service.propose(fixture(), 11L).id(),12L);
        var failingJdbc = new JdbcTemplate(java.util.Objects.requireNonNull(jdbc.getDataSource())) {
            @Override
            public int update(String sql, Object... args) {
                if ("status".equals(failure) && sql.contains("SET status='APPLIED'")) return 0;
                return super.update(sql,args);
            }
            @Override
            public <T> T queryForObject(String sql, Class<T> type, Object... args) {
                if (sql.contains("INSERT INTO app.mrr_data_quality_repair_event") && "APPLIED".equals(args[2])) {
                    if ("audit".equals(failure)) throw new org.springframework.dao.EmptyResultDataAccessException(1);
                    if ("throw".equals(failure)) throw new IllegalStateException("synthetic audit failure");
                }
                return super.queryForObject(sql,type,args);
            }
        };
        var failing = new DataQualityRepairOrderService(failingJdbc,
                new DataQualityServiceImpl(jdbc,new SimpleMeterRegistry()),
                mock(DeploymentReadinessService.class),mock(MaintenanceModeService.class),true, org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        assertThatThrownBy(() -> tx.execute(status -> failing.apply(order.id(),12L)))
                .hasMessageContaining("throw".equals(failure) ? "synthetic audit failure" : "工单");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,order.scanId())).isNull();
        assertThat(service.get(order.id()).status()).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_repair_event WHERE order_id=?",Long.class,order.id())).isEqualTo(2L);
    }

    @Test
    void approvedOrderRejectsNewAmbiguityAndExpiry() {
        var service = service(true);
        var order = service.approve(service.propose(fixture(),11L).id(),12L);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah) VALUES ('7654321')");
        assertThatThrownBy(() -> service.apply(order.id(),12L)).hasMessageContaining("不唯一");
        jdbc.update("UPDATE app.mrr_data_quality_repair_order SET approved_at=clock_timestamp()-interval '25 hours' WHERE id=?",order.id());
        assertThat(service.list(null,null,null,12).transitionBlocks())
                .containsEntry(Long.toString(order.id()),"APPROVAL_EXPIRED");
        assertThatThrownBy(() -> service.apply(order.id(),12L)).hasMessageContaining("过期");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,order.scanId())).isNull();
    }

    @Test
    void verifiedRecurrenceNeedsNewSuccessfulRunAndNewApproval() {
        var service = service(true);
        long oldIssue = fixture();
        var old = service.approve(service.propose(oldIssue,11L).id(),12L);
        service.apply(old.id(),12L);
        service.verify(old.id(),13L);
        // Construct a synthetic recurrence using the existing trigger (ambiguity then resolution).
        long duplicate = LegacyArchiveRows.queryForObject(jdbc, "INSERT INTO app.mr_archive(bah) VALUES ('7654321') RETURNING id",Long.class);
        jdbc.update("UPDATE app.mr_scan SET archive_id=NULL WHERE id=?",old.scanId());
        jdbc.update("DELETE FROM app.mr_archive WHERE id=?",duplicate);
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,old.scanId())).isNull();
        assertThatThrownBy(() -> service.propose(oldIssue,14L)).hasMessageContaining("重新成功检查");
        assertThat(service.get(old.id()).status()).isEqualTo("VERIFIED");
        long run = jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_run(status,triggered_by,started_at,completed_at)
                VALUES ('SUCCESS','synthetic',clock_timestamp(),clock_timestamp()) RETURNING id
                """,Long.class);
        long issue = jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,detail,detected_at)
                VALUES (?,'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED','synthetic','WARNING','mr_scan',?,'7654321','synthetic',clock_timestamp()) RETURNING id
                """,Long.class,run,Integer.toString(old.scanId()));
        var next = service.propose(issue,14L);
        assertThat(next.reopenedFrom()).isEqualTo(old.id());
        assertThat(next.approvedBy()).isNull();
        assertThat(next.status()).isEqualTo("PROPOSED");
        assertThat(service.get(old.id()).status()).isEqualTo("SUPERSEDED");
        assertThat(service.events(old.id(),0)).extracting(DataQualityRepairOrderService.Event::action)
                .containsExactly("PROPOSED","APPROVED","APPLIED","VERIFIED","SUPERSEDED");
        assertThat(service.list(null,issue,null,14L).orders()).extracting(DataQualityRepairOrderService.Order::id)
                .containsExactly(next.id(),old.id());
        assertThatThrownBy(() -> service.approve(next.id(),14L)).hasMessageContaining("不同");
        assertThatThrownBy(() -> service.propose(issue,15L)).hasMessageContaining("有效修复工单");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,old.scanId())).isNull();
        assertThat(service.approve(next.id(),15L).status()).isEqualTo("APPROVED");
    }

    @Test
    void normalBoxAssociationUsesSameApprovalWithoutTouchingScanOrBoxFacts() {
        var service=service(true);
        long scanIssue=fixture();
        var scanOrder=service.propose(scanIssue,11L);
        long box=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(id,bah,box_no,status) VALUES (?,'654321','synthetic-box','NORMAL') RETURNING id",Long.class,scanOrder.scanId());
        long target=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('654321') RETURNING id",Long.class);
        long issue=boxIssue(box,"BOX_ARCHIVE_LINK_MISSING","mr_archive_box_record","654321");
        var order=service.propose(issue,11L);
        assertThat(order.scanId()).isNull();
        assertThat(order.entityType()).isEqualTo("mr_archive_box_record");
        assertThat(order.entityId()).isEqualTo(Long.toString(box));
        assertThat(order.targetArchiveId()).isEqualTo(target);
        assertThat(service.list(null,issue,null,11L).orders()).extracting(DataQualityRepairOrderService.Order::id).containsExactly(order.id());
        assertThat(service.list(null,scanIssue,null,11L).orders()).extracting(DataQualityRepairOrderService.Order::id).containsExactly(scanOrder.id());
        assertThatThrownBy(()->service.approve(order.id(),11L)).hasMessageContaining("不同");
        service.approve(order.id(),12L);
        assertThat(service.list(null, issue, null, 12L).compensationHints())
                .containsEntry(Long.toString(order.id()), "RELINK");
        assertThat(service.apply(order.id(),12L).status()).isEqualTo("APPLIED");
        assertThat(service.verify(order.id(),13L).status()).isEqualTo("VERIFIED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,box)).isEqualTo(target);
        assertThat(jdbc.queryForObject("SELECT box_no FROM app.mr_archive_box_record WHERE id=?",String.class,box)).isEqualTo("synthetic-box");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanOrder.scanId())).isNull();
        assertThatThrownBy(()->service.compensate(order.id(),12L)).hasMessageContaining("重新关联");
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah) VALUES ('654321')");
        assertThat(service.compensate(order.id(),12L).status()).isEqualTo("COMPENSATED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,box)).isNull();
    }

    @Test
    void nonNormalBoxAndUnsupportedStatisticsCannotBeRepaired() {
        var service=service(true);
        long box=jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no,status) VALUES ('654321','synthetic-box','MISPLACED') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_archive(bah) VALUES ('654321')");
        long issue=boxIssue(box,"BOX_ARCHIVE_LINK_MISSING","mr_archive_box_record","654321");
        assertThatThrownBy(()->service.propose(issue,11L)).hasMessageContaining("确定性");
        long unsupported=boxIssue(box,"STATISTICS_ARCHIVE_LINK_MISSING","mr_statistics","654321");
        assertThatThrownBy(()->service.propose(unsupported,11L)).hasMessageContaining("仅支持");
        jdbc.update("UPDATE app.mr_archive_box_record SET status='NORMAL' WHERE id=?",box);
        var order=service.propose(issue,11L);
        service.approve(order.id(),12L);
        jdbc.update("UPDATE app.mr_archive_box_record SET box_no='changed' WHERE id=?",box);
        assertThatThrownBy(()->service.apply(order.id(),12L)).hasMessageContaining("变化");
        assertThat(service.get(order.id()).status()).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,box)).isNull();
    }

    @Test
    void patientReviewReusesOrdersButCannotApplyMedicalLink() {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','456') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh,name) VALUES ('10000001','000456','Synthetic') RETURNING id",Integer.class);
        var reviewRef=java.util.UUID.randomUUID();
        var service=service(true);
        assertThatThrownBy(()->service.proposePatientReview(patient,archive,reviewRef,11L)).hasMessageContaining("关闭");
        org.springframework.test.util.ReflectionTestUtils.setField(service,"patientReviewEnabled",true);
        assertThatThrownBy(()->service.proposePatientReview(patient,archive+1,reviewRef,11L)).hasMessageContaining("候选");
        assertThatThrownBy(()->service.proposePatientReview(patient,archive,reviewRef,11L)).hasMessageContaining("材料");
        var material=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),"a".repeat(64),11L);
        assertThatThrownBy(()->service.proposePatientReview(patient,archive,material,12L)).hasMessageContaining("核实人");
        var order=service.proposePatientReview(patient,archive,material,11L);
        assertThat(order.entityType()).isEqualTo("mr_patient");
        assertThat(order.entityId()).isEqualTo(Integer.toString(patient));
        assertThat(order.issueId()).isNull();
        assertThat(order.scanId()).isNull();
        assertThat(order.censusJobId()).isNull();
        assertThat(order.status()).isEqualTo("PROPOSED");
        assertThatThrownBy(()->service.proposePatientReview(patient,archive,material,11L)).hasMessageContaining("有效修复工单");
        assertThatThrownBy(()->service.approve(order.id(),12L)).hasMessageContaining("患者复核");
        assertThatThrownBy(()->service.approvePatientReview(order.id(),archive,material,11L)).hasMessageContaining("不同");
        assertThatThrownBy(()->service.approvePatientReview(order.id(),archive,java.util.UUID.randomUUID(),12L)).hasMessageContaining("复核引用");
        assertThat(service.approvePatientReview(order.id(),archive,material,12L).status()).isEqualTo("APPROVED");
        assertThatThrownBy(()->service.apply(order.id(),12L)).hasMessageContaining("正式关联尚未开放");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
        assertThat(service.events(order.id(),0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED");
        org.springframework.test.util.ReflectionTestUtils.setField(service,"patientReviewEnabled",false);
        assertThat(service.cancel(order.id(),12L).status()).isEqualTo("CANCELLED");
    }

    @Test
    void patientReviewRejectsStaleEvidenceAndKeepsOriginalSource() {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('123','Synthetic') RETURNING id",Integer.class);
        var ref=java.util.UUID.randomUUID();
        var service=service(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"patientReviewEnabled",true);
        var material=service.attestPatientReviewMaterial(patient,archive,ref,"a".repeat(64),11L);
        var order=service.proposePatientReview(patient,archive,material,11L);
        jdbc.update("UPDATE app.mr_patient SET name='Changed synthetic' WHERE id=?",patient);
        assertThatThrownBy(()->service.approvePatientReview(order.id(),archive,material,12L)).hasMessageContaining("证据已变化");
        assertThat(service.get(order.id()).status()).isEqualTo("PROPOSED");
        assertThat(service.events(order.id(),0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
        service.cancel(order.id(),11L);
        assertThatThrownBy(()->service.proposePatientReview(patient,archive,material,11L)).hasMessageContaining("证据已变化");
        var renewed=service.attestPatientReviewMaterial(patient,archive,ref,"b".repeat(64),11L);
        var next=service.proposePatientReview(patient,archive,renewed,11L);
        jdbc.update("INSERT INTO app.mr_patient(bah) VALUES ('000123')");
        assertThatThrownBy(()->service.approvePatientReview(next.id(),archive,renewed,12L)).hasMessageContaining("候选");
        assertThat(service.get(next.id()).status()).isEqualTo("PROPOSED");
    }

    @Test
    void revokedPatientMaterialCannotAuthorizeReview() {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah) VALUES ('123') RETURNING id",Integer.class);
        var service=service(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"patientReviewEnabled",true);
        assertThatThrownBy(()->service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),"invalid",11L)).hasMessageContaining("材料");
        var ref=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),"a".repeat(64),11L);
        var order=service.proposePatientReview(patient,archive,ref,11L);
        service.revokePatientReviewMaterial(ref,13L);
        assertThatThrownBy(()->service.approvePatientReview(order.id(),archive,ref,12L)).hasMessageContaining("撤销");
        assertThat(service.get(order.id()).status()).isEqualTo("PROPOSED");
        service.cancel(order.id(),11L);
        assertThatThrownBy(()->service.proposePatientReview(patient,archive,ref,11L)).hasMessageContaining("撤销");
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
    }

    private long boxIssue(long entity,String check,String type,String bah) {
        long run=jdbc.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','test') RETURNING id",Long.class);
        return jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,detail)
                VALUES (?,?,'synthetic','WARNING',?,?,?,'synthetic') RETURNING id
                """,Long.class,run,check,type,Long.toString(entity),bah);
    }

    private DataQualityRepairOrderService service(boolean enabled) {
        return new DataQualityRepairOrderService(jdbc, new DataQualityServiceImpl(jdbc, new SimpleMeterRegistry()),
                mock(DeploymentReadinessService.class), mock(MaintenanceModeService.class), enabled, org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
    }

    @Test
    void previewRequiresUniqueResolutionAcrossBothKeys() {
        long issue = fixture();
        var quality = new DataQualityServiceImpl(jdbc, new SimpleMeterRegistry());
        assertThat(quality.previewRepair(issue)).containsEntry("deterministic", true).containsEntry("canApply", false);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10177771','7654321')");
        assertThat(quality.previewRepair(issue)).containsEntry("deterministic", false).containsEntry("canApply", false);
    }

    @Test
    void previewReportsTruncationWithoutExpandingTheResponse() {
        long issue = fixture();
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah) SELECT '7654321' FROM generate_series(1,5)");
        var quality = new DataQualityServiceImpl(jdbc, new SimpleMeterRegistry());
        var result = quality.previewRepair(issue);
        assertThat(result).containsEntry("candidateTruncated", true).containsEntry("deterministic", false);
        assertThat((java.util.List<?>) result.get("candidateArchives")).hasSize(5);
    }

    private long fixture() {
        int scan = jdbc.queryForObject("INSERT INTO app.mr_scan(bah,filename,uploadflag) VALUES ('7654321','synthetic.png',1) RETURNING id", Integer.class);
        jdbc.update("INSERT INTO app.mr_archive(bah) VALUES ('7654321')");
        long run = jdbc.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','test') RETURNING id", Long.class);
        return jdbc.queryForObject("""
            INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,detail)
            VALUES (?,'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED','synthetic','WARNING','mr_scan',?,'7654321','synthetic') RETURNING id
            """, Long.class, run, Integer.toString(scan));
    }
}
