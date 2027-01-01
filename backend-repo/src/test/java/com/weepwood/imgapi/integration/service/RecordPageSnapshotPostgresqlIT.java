package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.controller.ArchiveBoxRecordController;
import com.weepwood.imgapi.controller.PatientController;
import com.weepwood.imgapi.controller.SystemErrorController;
import com.weepwood.imgapi.dto.req.ArchiveBoxLookupRequest;
import com.weepwood.imgapi.dto.resp.ArchiveBoxLookupRow;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.mapper.SystemErrorEventMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveBoxRecordService;
import com.weepwood.imgapi.service.PatientAnalyticsService;
import com.weepwood.imgapi.service.PatientImportService;
import com.weepwood.imgapi.service.PatientService;
import com.weepwood.imgapi.service.SystemErrorEventService;
import com.weepwood.imgapi.service.impl.ArchiveBoxRecordServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;

@MybatisTest(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(RecordPageSnapshotPostgresqlIT.Wiring.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RecordPageSnapshotPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired Wiring wiring;
    @Autowired ArchiveBoxRecordService boxes;
    @Autowired PatientService patients;
    @Autowired PatientAnalyticsService analytics;
    @Autowired SystemErrorEventService errors;
    private final String marker = UUID.randomUUID().toString();

    // 委托到真实数据库，在首个结果集读完、后续查询开始前，让另一事务提交。
    static class Wiring {
        final AtomicReference<Runnable> afterRead = new AtomicReference<>();

        private <T> T observe(Class<T> type, T real, String... names) {
            var reads = Set.of(names);
            return mock(type, call -> {
                Object result = delegatesTo(real).answer(call);
                if (reads.contains(call.getMethod().getName())) {
                    var write = afterRead.getAndSet(null);
                    if (write != null) write.run();
                }
                return result;
            });
        }

        @Bean ArchiveBoxRecordService boxes(ArchiveBoxRecordMapper mapper) {
            return new ArchiveBoxRecordServiceImpl(observe(ArchiveBoxRecordMapper.class, mapper, "findPage", "findBoxGroups"),
                    mock(MedicalAccess.class), mock(CacheManager.class));
        }

        @Bean PatientService patients(SearchMapper mapper) {
            return new PatientService(observe(SearchMapper.class, mapper, "findPatientEditPage"), mock(MedicalAccess.class));
        }

        @Bean PatientAnalyticsService analytics(JdbcTemplate jdbc) {
            return new PatientAnalyticsService(observe(JdbcTemplate.class, jdbc, "query", "queryForObject"));
        }

        @Bean SystemErrorEventService errors(SystemErrorEventMapper mapper) {
            return new SystemErrorEventService(observe(SystemErrorEventMapper.class, mapper, "search"));
        }
    }

    private void afterFirstRead(Runnable change) {
        var writer = new TransactionTemplate(manager);
        writer.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
        wiring.afterRead.set(() -> writer.executeWithoutResult(tx -> change.run()));
    }

    @AfterEach
    void cleanup() {
        wiring.afterRead.set(null);
        jdbc.update("DELETE FROM app.mr_archive_box_record WHERE remark=?", marker);
        jdbc.update("DELETE FROM app.mr_patient WHERE department=?", marker);
        jdbc.update("DELETE FROM app.system_error_event WHERE module=?", marker);
    }

    @Test
    void batchPickListMatchesOnlyOriginalShelfAndRecordCodes() {
        var endpoint = new ArchiveBoxRecordController(boxes);
        var shelf = "00" + marker;
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,sjh,box_no,remark) VALUES (?,?,?,?)",
                "00000425", shelf, "A-01", marker);
        var request = new ArchiveBoxLookupRequest(List.of(
                new ArchiveBoxLookupRequest.Item(null, marker),
                new ArchiveBoxLookupRequest.Item("425", shelf),
                new ArchiveBoxLookupRequest.Item("00000425", shelf)));
        var result = endpoint.lookupBatch(request).getData();
        assertThat(result).containsExactly(
                new ArchiveBoxLookupRow(null, marker, null, "NOT_FOUND"),
                new ArchiveBoxLookupRow("425", shelf, null, "MISMATCH"),
                new ArchiveBoxLookupRow("00000425", shelf, "A-01", "NORMAL"));
        assertThat(endpoint.exportBatch(request).getData()).isEqualTo(result);
        jdbc.update("UPDATE app.mr_archive_box_record SET box_no='A-02' WHERE remark=?", marker);
        assertThat(endpoint.exportBatch(request).getData().getLast().boxNo()).isEqualTo("A-02");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bothBoxListsKeepTheRowAndCountFromTheSameRead(boolean grouped) {
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,box_no,remark) VALUES (?,?,?)", marker, marker, marker);
        var endpoint = new ArchiveBoxRecordController(boxes);
        afterFirstRead(() -> jdbc.update("DELETE FROM app.mr_archive_box_record WHERE remark=?", marker));
        var result = grouped ? endpoint.findBoxGroups(1, 1, marker).getData()
                : endpoint.findPage(1, 1, null, null, null, marker, "正常", "boxNo", "asc").getData();
        assertThat(wiring.afterRead.get()).isNull();
        assertThat(boxes.countBoxGroups(marker)).isZero();
        assertThat(result.getList()).hasSize(1);
        assertThat(result.getTotal()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"list", "missing", "groups", "summary"})
    void patientReportsStayConsistentWhileNewRecordsAreCommitted(String kind) {
        var endpoint = new PatientController(patients, mock(PatientImportService.class), analytics);
        insertPatients("a");
        var original = analytics.getSummary(2025);
        afterFirstRead(() -> insertPatients("b"));
        switch (kind) {
            case "list" -> assertThat(endpoint.listPatients(1, 2, marker).getData().getTotal()).isEqualTo(2L);
            case "missing" -> assertThat(endpoint.getMissingIdCardRecords(1, 1).getData().getTotal())
                    .isEqualTo(original.missingIdCardRecords());
            case "groups" -> assertThat(endpoint.getMultiRecordGroups(1, 1, true).getData().getTotal())
                    .isEqualTo(original.suspectedMultiRecordGroups() + original.confirmedMultiRecordGroups());
            case "summary" -> assertThat(endpoint.getAnalyticsSummary(2025).getData()).isEqualTo(original);
            default -> throw new AssertionError(kind);
        }
        assertThat(wiring.afterRead.get()).isNull();
        assertThat(patients.listPatients(1, 10, marker).getTotal()).isEqualTo(4L);
        assertThat(analytics.getSummary(2025).missingIdCardRecords()).isEqualTo(original.missingIdCardRecords() + 2);
    }

    @Test
    void patientTailPageCountsPreviousRowsAndEmptyNextPageKeepsTheSameTotal() {
        insertPatients("a");
        insertPatients("b");
        var tail = patients.listPatients(2, 3, marker);
        assertThat(tail.getList()).hasSize(1);
        assertThat(tail.getTotal()).isEqualTo(4L);
        assertThat(tail.getTotalPages()).isEqualTo(2);
        var beyond = patients.listPatients(3, 3, marker);
        assertThat(beyond.getList()).isEmpty();
        assertThat(beyond.getTotal()).isEqualTo(4L);
        assertThat(beyond.getTotalPages()).isEqualTo(2);
    }

    private void insertPatients(String suffix) {
        var group = marker + suffix;
        jdbc.update("""
                INSERT INTO app.mr_patient(bah,name,department,ruyuan)
                VALUES (?,?,?,DATE '2025-02-03'),(?,?,?,DATE '2025-02-04')
                """, group + "1", group, marker, group + "2", group, marker);
    }

    @Test
    void errorStatusChangeCannotRemoveAnOpenRowFromItsOwnTotal() {
        jdbc.update("""
                INSERT INTO app.system_error_event(error_id,fingerprint,level,module,logger_name,message_summary,status)
                VALUES (?,?, 'ERROR',?, 'synthetic','synthetic','OPEN')
                """, marker.replace("-", ""), marker, marker);
        afterFirstRead(() -> jdbc.update("UPDATE app.system_error_event SET status='RESOLVED' WHERE module=?", marker));
        var result = new SystemErrorController(errors).search(1, 1, null, "ERROR", "OPEN", marker, null).getData();
        assertThat(wiring.afterRead.get()).isNull();
        assertThat(errors.count(null, "ERROR", "OPEN", marker, null)).isZero();
        assertThat(result.getList()).singleElement().satisfies(event -> assertThat(event.getStatus()).isEqualTo("OPEN"));
        assertThat(result.getTotal()).isOne();
    }
}
