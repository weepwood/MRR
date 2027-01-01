package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ClassificationCatalogMapper;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.ocr.ClassificationEngine.Lexicon;
import com.weepwood.imgapi.ocr.ClassificationEngine.Rule;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ClassificationCatalogService;
import com.weepwood.imgapi.service.ClassificationCatalogService.Bundle;
import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@MybatisTest(properties = "mybatis.configuration.map-underscore-to-camel-case=true")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ClassificationCatalogPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired ClassificationCatalogMapper catalog;
    @Autowired ClassificationMapper mapper;
    @Autowired OcrMapper ocr;
    @Autowired JdbcTemplate jdbc;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired PlatformTransactionManager manager;
    final AuthSession actor = new AuthSession();
    ClassificationCatalogService service;

    @BeforeEach
    void setup() {
        actor.setId(9999999999L);
        actor.setUsername("synthetic-editor");
        var access = mock(MedicalAccess.class);
        when(access.require(actor.getId(), "ocr:config")).thenReturn(actor);
        var transactions = new TransactionTemplate(manager);
        // 由每次服务调用独立回滚到保存点，测试结束时再回滚整个合成样本。
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        service = new ClassificationCatalogService(catalog, mapper, ocr, access, transactions);
    }

    private static Bundle bundle(String name) {
        var rule = new Rule(null, 2, name, "TITLE", "EXACT", 1.25, false, false, 10, true);
        var word = new Lexicon(name, List.of("别名"), List.of("误字"));
        return new Bundle(name, List.of(rule), List.of(word));
    }

    private static void rejected(int code, ThrowableAssert.ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void renamePublicationAndRestoreKeepBothVersionsAligned() {
        String old = service.create(actor, bundle("初版"));
        service.publish(actor, old);
        String draft = service.create(actor, service.get(actor, old));
        service.update(actor, draft, bundle("新版"));
        assertThat(jdbc.queryForObject("SELECT name FROM app.mr_ocr_lexicon_set WHERE version=?", String.class, draft))
                .isEqualTo("新版");
        var read = service.get(actor, draft);
        assertThat(read.name()).isEqualTo("新版");
        assertThat(read.rules()).extracting(Rule::keyword).containsExactly("新版");
        assertThat(read.lexicon()).isEqualTo(bundle("新版").lexicon());
        service.publish(actor, draft);
        assertThat(ocr.ruleVersion()).isEqualTo(draft);
        assertThat(ocr.lexiconVersion()).isEqualTo(draft);
        assertThat(service.versions(actor)).extracting(ClassificationCatalogService.VersionView::status)
                .startsWith("PUBLISHED", "ARCHIVED");
        assertThat(service.get(actor, old).name()).isEqualTo("初版");
        rejected(409, () -> service.update(actor, old, bundle("覆盖")));
        rejected(409, () -> service.publish(actor, draft));
        rejected(404, () -> service.get(actor, "missing"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ARCHIVED", "PUBLISHED", "missing"})
    void mismatchedLexiconCannotBeEditedOrPublished(String state) {
        String version = service.create(actor, bundle("初版"));
        if ("missing".equals(state)) jdbc.update("DELETE FROM app.mr_ocr_lexicon_set WHERE version=?", version);
        else jdbc.update("UPDATE app.mr_ocr_lexicon_set SET status=? WHERE version=?", state, version);
        rejected(409, () -> service.get(actor, version));
        rejected(409, () -> service.update(actor, version, new Bundle("清空", List.of(), List.of())));
        rejected(409, () -> service.publish(actor, version));
        assertThat(mapper.rules(version)).extracting(Rule::keyword).containsExactly("初版");
        if (!"missing".equals(state)) assertThat(mapper.lexicon(version)).hasSize(1);
    }

    @Test
    void editingVisibleTermsKeepsDisabledTermsAndMetadataOutsideTheEditor() {
        String version = service.create(actor, bundle("初版"));
        jdbc.update("""
                UPDATE app.mr_ocr_lexicon_entry SET target_type=2,remark='保留' WHERE term='初版'
                AND lexicon_set_id=(SELECT id FROM app.mr_ocr_lexicon_set WHERE version=?)
                """, version);
        jdbc.update("""
                INSERT INTO app.mr_ocr_lexicon_entry(lexicon_set_id,term,enabled)
                SELECT id,'隐藏词',false FROM app.mr_ocr_lexicon_set WHERE version=?
                """, version);
        var visible = service.get(actor, version);
        assertThat(visible.lexicon()).hasSize(1);
        var revised = new Lexicon("初版", List.of("新别名"), List.of());
        service.update(actor, version, new Bundle("修订", visible.rules(), List.of(revised)));
        assertThat(service.get(actor, version).lexicon()).containsExactly(revised);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM app.mr_ocr_lexicon_entry e
                JOIN app.mr_ocr_lexicon_set l ON l.id=e.lexicon_set_id
                WHERE l.version=? AND ((e.term='隐藏词' AND NOT e.enabled)
                     OR (e.term='初版' AND e.target_type=2 AND e.remark='保留'))
                """, Integer.class, version)).isEqualTo(2);
        rejected(409, () -> service.update(actor, version, bundle("隐藏词")));
        assertThat(service.get(actor, version).lexicon()).containsExactly(revised);
    }

    @ParameterizedTest
    @CsvSource({"mr_classification_rule_entry,INSERT", "mr_ocr_lexicon_entry,INSERT",
            "mr_classification_rule_entry,DELETE", "mr_ocr_lexicon_entry,DELETE",
            "mr_classification_rule_set,UPDATE", "mr_ocr_lexicon_set,UPDATE"})
    void ignoredDraftWriteRollsBackEveryPart(String table, String operation) {
        String version = service.create(actor, bundle("原文"));
        var before = service.get(actor, version);
        skip(table, operation);
        rejected(409, () -> service.update(actor, version, bundle("修订")));
        assertThat(service.get(actor, version)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"mr_classification_rule_set", "mr_ocr_lexicon_set"})
    void ignoredParentInsertCannotCreateHalfAnEmptyDraft(String table) {
        var before = service.versions(actor);
        skip(table, "INSERT");
        rejected(409, () -> service.create(actor, new Bundle("空草稿", List.of(), List.of())));
        assertThat(service.versions(actor)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_ocr_lexicon_set WHERE name='空草稿'", Integer.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mr_classification_rule_set", "mr_ocr_lexicon_set"})
    void failedPublicationRestoresBothPreviousVersions(String table) {
        String old = service.create(actor, bundle("初版"));
        service.publish(actor, old);
        String draft = service.create(actor, bundle("新版"));
        skip(table, "UPDATE");
        rejected(409, () -> service.publish(actor, draft));
        assertThat(ocr.ruleVersion()).isEqualTo(old);
        assertThat(ocr.lexiconVersion()).isEqualTo(old);
        assertThat(service.versions(actor).getFirst().status()).isEqualTo("DRAFT");
    }

    @Test
    void invalidOrDuplicateRowsCannotReplaceTheLastReadableDraft() {
        String id = service.create(actor, new Bundle("空白", List.of(), List.of()));
        rejected(400, () -> service.publish(actor, id));
        var draft = bundle("内容");
        var rule = draft.rules().getFirst();
        var term = draft.lexicon().getFirst();
        rejected(400, () -> service.update(actor, id, new Bundle("重复", List.of(rule, rule), List.of())));
        rejected(400, () -> service.update(actor, id, new Bundle("重复", List.of(), List.of(term, term))));
        rejected(400, () -> service.update(actor, id, new Bundle("非法", List.of(),
                List.of(new Lexicon("词", List.of(" "), List.of())))));
        assertThat(service.get(actor, id)).isEqualTo(new Bundle("空白", List.of(), List.of()));
    }

    @Test
    void sharedQueueSnapshotBlocksPublicationUntilItsTransactionEnds() throws Exception {
        String version = service.create(actor, bundle("待发布"));
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("SELECT pg_try_advisory_xact_lock_shared(1804519)");
                 var row = statement.executeQuery()) {
                assertThat(row.next() && row.getBoolean(1)).isTrue();
                rejected(409, () -> service.publish(actor, version));
                assertThat(service.versions(actor).getFirst().status()).isEqualTo("DRAFT");
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void editorCannotTakeEitherParentWhileTheBundleIsBeingRead() throws Exception {
        String version = service.create(actor, bundle("并发读取"));
        try (var other = dataSource.getConnection()) {
            var access = mock(MedicalAccess.class);
            when(access.require(actor.getId(), "ocr:config")).thenReturn(actor);
            var reads = mock(ClassificationMapper.class, org.mockito.AdditionalAnswers.delegatesTo(mapper));
            doAnswer(call -> {
                for (var table : List.of("mr_classification_rule_set", "mr_ocr_lexicon_set")) {
                    try (var query = other.prepareStatement("SELECT id FROM app." + table + " WHERE version=? FOR UPDATE NOWAIT")) {
                        query.setString(1, version);
                        assertThatThrownBy(query::executeQuery).isInstanceOfSatisfying(java.sql.SQLException.class,
                                ex -> assertThat(ex.getSQLState()).isEqualTo("55P03"));
                    }
                }
                return mapper.rules(version);
            }).when(reads).rules(version);
            var reader = new ClassificationCatalogService(catalog, reads, ocr, access, new TransactionTemplate(manager));
            assertThat(reader.get(actor, version).lexicon()).isEqualTo(bundle("并发读取").lexicon());
            verify(reads).rules(version);
            service.update(actor, version, bundle("读取后修订"));
            assertThat(service.get(actor, version).name()).isEqualTo("读取后修订");
        } finally {
            jdbc.update("DELETE FROM app.mr_classification_rule_set WHERE version=?", version);
            jdbc.update("DELETE FROM app.mr_ocr_lexicon_set WHERE version=?", version);
        }
    }

    @Test
    void subMilliscaleWeightCannotBeSavedAsAnUnpublishableZero() {
        var tiny = new Rule(null, 2, "标题", "TITLE", "EXACT", 0.0001, false, false, 5, true);
        var before = service.versions(actor);
        rejected(400, () -> service.create(actor, new Bundle("过小", List.of(tiny), List.of())));
        assertThat(service.versions(actor)).isEqualTo(before);
    }

    @Test
    void smallestVisibleWeightSurvivesSaveAndPublish() {
        var minimum = new Rule(null, 2, "标题", "TITLE", "EXACT", 0.001, false, false, 5, true);
        String version = service.create(actor, new Bundle("最小权重", List.of(minimum), List.of()));
        service.publish(actor, version);
        assertThat(service.get(actor, version).rules().getFirst().weight()).isEqualTo(0.001);
    }

    @Test
    void missedDeletionWithTheSameKeyReturnsAConflictAndRestoresTheDraft() {
        String version = service.create(actor, bundle("原文"));
        var previous = service.get(actor, version);
        skip("mr_classification_rule_entry", "DELETE");
        rejected(409, () -> service.update(actor, version, bundle("原文")));
        assertThat(service.get(actor, version)).isEqualTo(previous);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "unpaired"})
    void ruleTestKeepsTheSameVersionErrorsAsTheEditor(String state) {
        var access = mock(MedicalAccess.class);
        when(access.require(actor.getId(), "ocr:config")).thenReturn(actor);
        var facts = mock(OcrMapper.class);
        var fact = new com.weepwood.imgapi.ocr.OcrModels.Fact();
        fact.setArchiveId(42L);
        fact.setLinesJson("[]");
        when(facts.fact(9)).thenReturn(fact);
        when(facts.belongs(9,42L)).thenReturn(true);
        var nested = new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        var test = new ClassificationCatalogService(catalog, mapper, facts, access, nested);
        if ("missing".equals(state)) {
            rejected(404, () -> test.test(actor, "missing", 9));
        } else {
            String version = service.create(actor, bundle("未发布"));
            jdbc.update("DELETE FROM app.mr_ocr_lexicon_set WHERE version=?", version);
            rejected(409, () -> test.test(actor, version, 9));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "keyword", "term", "alias", "error"})
    void invalidDatabaseTextCannotReplaceAnExistingDraft(String field) {
        var valid = bundle("扩展字𠮷");
        String version = service.create(actor, valid);
        var existing = service.get(actor, version);
        String malformed = "合成" + (char) 0 + "文本";
        String unpaired = "残缺" + (char) 0xd800;
        var invalid = new Bundle("name".equals(field) ? malformed : "改版",
                "keyword".equals(field) ? bundle(malformed).rules() : valid.rules(),
                List.of(new Lexicon("term".equals(field) ? unpaired : "词条",
                        List.of("alias".equals(field) ? malformed : "别名"),
                        List.of("error".equals(field) ? unpaired : "误字"))));
        rejected(400, () -> service.update(actor, version, invalid));
        assertThat(service.get(actor, version)).isEqualTo(existing);
    }

    @Test
    void lexiconTextLimitsApplyToIndividualAliasesAndOcrCorrections() {
        String longest = "测".repeat(256);
        var word = new Lexicon("词", List.of(longest), List.of(longest));
        var draft = new Bundle("边界", List.of(), List.of(word));
        String version = service.create(actor, draft);
        for (var invalid : List.of(new Lexicon("词", java.util.Collections.singletonList(null), List.of()),
                new Lexicon("词", List.of(), List.of(longest + "试")))) {
            rejected(400, () -> service.update(actor, version, new Bundle("修改", List.of(), List.of(invalid))));
            assertThat(service.get(actor, version)).isEqualTo(draft);
        }
    }

    @Test
    void serializationFailureRollsBackAllEarlierChangesToTheDraft() {
        class BrokenAliases extends java.util.ArrayList<String> {
            @com.fasterxml.jackson.annotation.JsonValue
            public String brokenValue() { throw new IllegalStateException("synthetic conversion failure"); }
        }
        String version = service.create(actor, bundle("保存前"));
        var before = service.get(actor, version);
        var invalid = new Bundle("编辑后", bundle("新关键词").rules(),
                List.of(new Lexicon("新词条", new BrokenAliases(), List.of())));
        rejected(400, () -> service.update(actor, version, invalid));
        assertThat(service.get(actor, version)).isEqualTo(before);
    }

    @Test
    void testReadsOnlyTheSelectedRuleVersionAndDoesNotPublishIt() {
        String version = service.create(actor, bundle("标题"));
        var access = mock(MedicalAccess.class);
        when(access.require(actor.getId(), "ocr:config")).thenReturn(actor);
        var facts = mock(OcrMapper.class);
        var test = new ClassificationCatalogService(catalog, mapper, facts, access, new TransactionTemplate(manager));
        rejected(404, () -> test.test(actor, version, 9));
        var fact = new com.weepwood.imgapi.ocr.OcrModels.Fact();
        fact.setArchiveId(42L);
        fact.setImageWidth(100);
        fact.setImageHeight(100);
        fact.setLinesJson("""
                [{"text":"标题","confidence":0.99,"box":[0,0,50,10]}]
                """);
        when(facts.fact(9)).thenReturn(fact);
        rejected(404, () -> test.test(actor, version, 9));
        when(facts.belongs(9, 42L)).thenReturn(true);
        assertThat(test.test(actor, version, 9).targetType()).isEqualTo(2);
        fact.setLinesJson("not-json");
        rejected(400, () -> test.test(actor, version, 9));
        assertThat(service.versions(actor).getFirst().status()).isEqualTo("DRAFT");
        verify(access, times(4)).require(actor.getId(), "record:read", "ocr:text-read");
    }

    private void skip(String table, String operation) {
        jdbc.execute("""
                CREATE FUNCTION pg_temp.skip_catalog_change() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RETURN NULL; END $$
                """);
        jdbc.execute("CREATE TRIGGER skip_catalog_change BEFORE " + operation + " ON app." + table
                + " FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_catalog_change()");
    }
}
