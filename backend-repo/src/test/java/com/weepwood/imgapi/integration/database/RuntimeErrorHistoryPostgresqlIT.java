package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.entity.SystemErrorEvent;
import com.weepwood.imgapi.mapper.SystemErrorEventMapper;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.utils.RuntimeErrorSanitizer;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDateTime;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
class RuntimeErrorHistoryPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired SystemErrorEventMapper mapper;
    @Test
    void lateHistoryCannotEvictMoreRecentOccurrencesOrTheirSearchableIds() {
        String fingerprint = UUID.randomUUID().toString();
        var now = jdbc.queryForObject("SELECT LOCALTIMESTAMP(0)", LocalDateTime.class);
        var first = event(fingerprint, now.minusDays(3), "first");
        mapper.upsert(first);
        var recent = new java.util.ArrayList<SystemErrorEvent>();
        for (int i = 0; i < 50; i++) {
            var occurrence = event(fingerprint, now.minusHours(2).plusMinutes(i), "recent-" + i);
            recent.add(occurrence);
            assertThat(mapper.upsert(occurrence)).isOne();
        }
        long id = jdbc.queryForObject("SELECT id FROM app.system_error_event WHERE fingerprint=?", Long.class, fingerprint);
        assertThat(mapper.updateStatus(id, "RESOLVED", "synthetic-operator")).isOne();
        var late = event(fingerprint, now.minusDays(2), "late");
        assertThat(mapper.upsert(late)).isOne();
        assertThat(mapper.upsert(late)).isZero();
        var row = mapper.search(first.getErrorId(), null, null, null, null, 1, 0).getFirst();
        assertThat(row.getRecent24hCount()).isEqualTo(50);
        assertThat(row.getOccurrenceCount()).isEqualTo(52);
        assertThat(row.getStatus()).isEqualTo("RESOLVED");
        assertThat(row.getRequestId()).isEqualTo("recent-49");
        assertThat(mapper.count(recent.getFirst().getErrorId(), null, null, null, null)).isOne();
        assertThat(mapper.count(late.getErrorId(), null, null, null, null)).isZero();

        // 同时刻的两次独立事件均应保留，删除最早的一次。
        var tied = event(fingerprint, recent.getLast().getLastSeenAt(), "tied");
        assertThat(mapper.upsert(tied)).isOne();
        assertThat(mapper.count(recent.getFirst().getErrorId(), null, null, null, null)).isZero();
        assertThat(mapper.count(recent.getLast().getErrorId(), null, null, null, null)).isOne();
        assertThat(mapper.count(tied.getErrorId(), null, null, null, null)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT cardinality(error_ids)=50 AND cardinality(recent_seen_at)=50
                FROM app.system_error_event WHERE id=?
                """, Boolean.class, id)).isTrue();
    }

    @Test
    void legacyAliasWithoutAnObservationTimeIsNotCountedAsAnOccurrence() {
        String fingerprint = UUID.randomUUID().toString();
        var now = jdbc.queryForObject("SELECT LOCALTIMESTAMP(0)", LocalDateTime.class);
        var recent = event(fingerprint, now.minusHours(1), "current");
        mapper.upsert(recent);
        // 历史升级只为整组回填过一次 last_seen_at，编号数组可能更长。
        jdbc.update("""
                UPDATE app.system_error_event SET error_ids=ARRAY['legacy-alias']::varchar(32)[] || error_ids
                WHERE fingerprint=?
                """, fingerprint);
        mapper.upsert(event(fingerprint, now.minusDays(3), "late"));
        var rows = mapper.search("legacy-alias", null, null, null, null, 5, 0);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getRecent24hCount()).isOne();
            assertThat(row.getLastSeenAt()).isEqualTo(recent.getLastSeenAt());
        });
    }

    @Test void olderImportedEventsCannotMoveLastSeenBackwardsOrReopenResolvedErrors() {
        String fingerprint=UUID.randomUUID().toString();
        LocalDateTime current=LocalDateTime.now().minusHours(1).withNano(0);
        mapper.upsert(event(fingerprint,current,"current-request"));
        long id=jdbc.queryForObject("SELECT id FROM app.system_error_event WHERE fingerprint=?",Long.class,fingerprint);
        mapper.updateStatus(id,"RESOLVED","synthetic-operator");
        mapper.upsert(event(fingerprint,current.minusHours(1),"historical-request"));
        SystemErrorEvent result=mapper.findById(id);
        assertThat(result.getFirstSeenAt()).isEqualTo(current.minusHours(1));
        assertThat(result.getLastSeenAt()).isEqualTo(current);
        assertThat(result.getStatus()).isEqualTo("RESOLVED");
        assertThat(result.getRequestId()).isEqualTo("current-request");
        assertThat(result.getOccurrenceCount()).isEqualTo(2);
        mapper.upsert(event(fingerprint,LocalDateTime.now().plusSeconds(2).withNano(0),"new-request"));
        assertThat(mapper.findById(id).getStatus()).isEqualTo("OPEN");
        assertThat(mapper.findById(id).getRequestId()).isEqualTo("new-request");
    }
    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void aggregateSqlFailureRollsBackReceiptAndRetryCommitsExactlyOnce() {
        var event=event(UUID.randomUUID().toString(),LocalDateTime.now(),"synthetic-retry");
        event.setLevel("INVALID-LEVEL-TOO-LONG");
        try {
            assertThatThrownBy(() -> mapper.upsert(event)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.runtime_error_projection_receipt WHERE event_id=CAST(? AS UUID)",Long.class,event.getProjectionEventId())).isZero();
            event.setLevel("ERROR");
            assertThat(mapper.upsert(event)).isEqualTo(1);
            assertThat(mapper.upsert(event)).isZero();
            assertThat(jdbc.queryForObject("SELECT occurrence_count FROM app.system_error_event WHERE fingerprint=?",Long.class,event.getFingerprint())).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM app.system_error_event WHERE fingerprint=?",event.getFingerprint());
            jdbc.update("DELETE FROM app.runtime_error_projection_receipt WHERE event_id=CAST(? AS UUID)",event.getProjectionEventId());
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void listModulesReturnsDedupedSortedNamesWithoutBlankValues() {
        String fingerprintA=UUID.randomUUID().toString();
        String fingerprintB=UUID.randomUUID().toString();
        String fingerprintC=UUID.randomUUID().toString();
        var eventA=event(fingerprintA,LocalDateTime.now(),"synthetic-modules-a");
        var eventB=event(fingerprintB,LocalDateTime.now(),"synthetic-modules-b");
        eventB.setModule("synthetic-alpha");
        var eventC=event(fingerprintC,LocalDateTime.now(),"synthetic-modules-c");
        eventC.setModule("");
        var eventD=event(fingerprintA,LocalDateTime.now().plusSeconds(1),"synthetic-modules-a");
        try {
            mapper.upsert(eventA);
            mapper.upsert(eventB);
            mapper.upsert(eventC);
            // 同指纹重复 upsert 不产生重复模块名。
            mapper.upsert(eventD);
            java.util.List<String> modules=mapper.listModules();
            assertThat(modules).containsSubsequence("synthetic","synthetic-alpha");
            assertThat(modules.stream().noneMatch(String::isBlank)).isTrue();
        } finally {
            jdbc.update("DELETE FROM app.system_error_event WHERE fingerprint IN (?,?,?)",fingerprintA,fingerprintB,fingerprintC);
            jdbc.update("DELETE FROM app.runtime_error_projection_receipt WHERE event_id IN (CAST(? AS UUID),CAST(? AS UUID),CAST(? AS UUID),CAST(? AS UUID))",
                    eventA.getProjectionEventId(),eventB.getProjectionEventId(),eventC.getProjectionEventId(),eventD.getProjectionEventId());
        }
    }

    private SystemErrorEvent event(String fingerprint,LocalDateTime at,String requestId) {
        var event=new SystemErrorEvent();event.setProjectionEventId(UUID.randomUUID().toString());event.setFingerprint(fingerprint);event.setErrorId(RuntimeErrorSanitizer.newErrorId());
        event.setFirstSeenAt(at);event.setLastSeenAt(at);event.setLevel("ERROR");event.setLoggerName("synthetic");
        event.setModule("synthetic");event.setMessageSummary("[MESSAGE OMITTED]");event.setStackTrace("");event.setRequestId(requestId);
        return event;
    }
}
