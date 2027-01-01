package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.*;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({ArchiveReadAssemblyService.class,ArchiveIdentityObservationRepository.class,ArchiveReadObservationRepository.class,
    SearchServiceImpl.class,MedicalAccess.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveIdentitySnapshotExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired ArchiveReadAssemblyService assembler;
    @Autowired SearchService patients;
    static final long A=9007199254840993L,B=A+1,C=A+2;
    long actor;
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.r3.snapshot.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE id BETWEEN ? AND ?",Long.class,A,C)).isZero();
        actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-g02-"+UUID.randomUUID());
        var auth=new AuthSession();auth.setId(actor);AuthContext.setCurrentUser(auth);
    }
    @AfterEach void cleanup(){
        AuthContext.clear();
        jdbc.update("DELETE FROM app.mr_patient WHERE archive_id BETWEEN ? AND ?",A,C);
        jdbc.update("DELETE FROM app.mr_archive WHERE id BETWEEN ? AND ?",A,C);
        jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    void insert(long id,String bah,String sjh){assertThat(jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",id,bah,sjh)).isEqualTo(1);}
    Map<String,Object> resolve(String bah,String sjh){return jdbc.queryForMap("SELECT archive_id,resolution_state,candidate_count_lower_bound,rule_version FROM app.resolve_archive_identity_v1(?,?)",bah,sjh);}
    void expect(String bah,String sjh,String state,Long id,int n){
        assertThat(resolve(bah,sjh)).containsEntry("resolution_state",state).containsEntry("archive_id",id).containsEntry("candidate_count_lower_bound",n).containsEntry("rule_version",1);
    }
    void notDisclosed(long id,ArchiveReadModel.IdentityState expected){
        var r=assembler.observe(id);
        assertThat(r.identity().state()).isEqualTo(expected);
        assertThat(r.identity().archiveId()).isNull();
        assertThat(r.identity().bah()).isNull();
        assertThat(r.patient().header()).isNull();
        assertThat(r.patient().state()).isEqualTo(ArchiveReadModel.PatientState.NOT_OBSERVED);
    }
    TransactionTemplate reader(){
        var t=new TransactionTemplate(manager);t.setReadOnly(true);t.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);t.setTimeout(5);return t;
    }
    TransactionTemplate writer(){
        var t=new TransactionTemplate(manager);t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);return t;
    }
    @Test void normalizationAndCollision(){
        insert(A,"10112233","7654321");
        expect(" 010112233 "," 07654321 ","UNIQUE_MATCH",A,1);
        expect("10112233","7654321","UNIQUE_MATCH",A,1);
        expect("10112233",null,"IDENTITY_INSUFFICIENT",null,0);
        expect("10112233"," ","IDENTITY_INSUFFICIENT",null,0);
        expect("10112233","0","INVALID_CODE",null,0);
        expect("10112233","9223372036854775808","INVALID_CODE",null,0);
        expect("ABC","7654321","INVALID_CODE",null,0);
        expect("abc","7654321","INVALID_CODE",null,0);
        expect("10112233","７６５４３２１","INVALID_CODE",null,0);
        expect("10112233","765 4321","INVALID_CODE",null,0);
        expect("10112233","\t7654321","INVALID_CODE",null,0);
        expect("10112233' OR 1=1","7654321","INVALID_CODE",null,0);
        assertThat(jdbc.queryForObject("SELECT app.numeric_code_key(' ABC ')",String.class)).isEqualTo("ABC");
        assertThat(jdbc.queryForObject("SELECT app.numeric_code_key(' abc ')",String.class)).isEqualTo("abc");
        insert(B,"10112233","07654321");
        expect("10112233","7654321","AMBIGUOUS",null,2);
        notDisclosed(A,ArchiveReadModel.IdentityState.REVIEW_REQUIRED);
        notDisclosed(B,ArchiveReadModel.IdentityState.REVIEW_REQUIRED);
        System.out.println("G02_NORMALIZATION resolver_cases=13 case_keys=2 rejected_master=2");
    }
    @Test void concurrentCompetingInsertAndUpdateKeepRepeatableRead(){
        insert(A,"10112233","7654321");
        reader().executeWithoutResult(tx->{
            String snapshot=jdbc.queryForObject("SELECT pg_current_snapshot()::text",String.class);
            int pid=jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class);
            expect("10112233","7654321","UNIQUE_MATCH",A,1);
            writer().executeWithoutResult(w->{
                assertThat(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class)).isNotEqualTo(pid);
                insert(B,"10112233","07654321");
            });
            expect("10112233","7654321","UNIQUE_MATCH",A,1);
            assertThat(jdbc.queryForObject("SELECT pg_current_snapshot()::text",String.class)).isEqualTo(snapshot);
            assertThat(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class)).isEqualTo(pid);
        });
        expect("10112233","7654321","AMBIGUOUS",null,2);
        notDisclosed(A,ArchiveReadModel.IdentityState.REVIEW_REQUIRED);
        reader().executeWithoutResult(tx->{
            expect("10112233","7654321","AMBIGUOUS",null,2);
            writer().executeWithoutResult(w->assertThat(jdbc.update("UPDATE app.mr_archive SET sjh='7654322' WHERE id=?",B)).isEqualTo(1));
            expect("10112233","7654321","AMBIGUOUS",null,2);
        });
        expect("10112233","7654321","UNIQUE_MATCH",A,1);
        expect("10112233","7654322","UNIQUE_MATCH",B,1);
        assertThat(assembler.observe(A).identity().archiveId()).isEqualTo(Long.toString(A));
        System.out.println("G02_CONCURRENT resolver_cases=7 commits=2 wrong_unique=0");
    }
    @Test void simulatedReorganizationNeverRedirectsIdBoundRead(){
        insert(A,"10112233","7654321");
        insert(B,"10112233","7654322");
        expect("10112233","7654321","UNIQUE_MATCH",A,1);
        expect("10112233","7654322","UNIQUE_MATCH",B,1);
        // Simulate a merge-like removal, not a product merge API or alias ledger.
        writer().executeWithoutResult(w->assertThat(jdbc.update("DELETE FROM app.mr_archive WHERE id=?",B)).isEqualTo(1));
        expect("10112233","7654322","NO_MATCH",null,0);
        notDisclosed(B,ArchiveReadModel.IdentityState.MASTER_NOT_FOUND);
        // Simulate split-like creation with a distinct new identifier and reused code.
        insert(C,"10112233","7654322");
        expect("10112233","7654322","UNIQUE_MATCH",C,1);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,?,?,'synthetic-new')",C,"10112233","7654322");
        var old=patients.getPatientByArchive(B,"10112233","7654322");
        assertThat(old.state()).isEqualTo("REVIEW_REQUIRED");
        assertThat(old.patient()).isNull();
        var wrong=patients.getPatientByArchive(A,"10112233","7654322");
        assertThat(wrong.state()).isEqualTo("REVIEW_REQUIRED");
        assertThat(wrong.patient()).isNull();
        var current=patients.getPatientByArchive(C,"10112233","7654322");
        assertThat(current.state()).isEqualTo("LINKED");
        assertThat(current.archiveId()).isEqualTo(Long.toString(C));
        System.out.println("G02_REORG resolver_cases=4 old_id_rejected=2 new_id_linked=1");
    }
    @Test void expiredExportedSnapshotAndTimedOutTransactionReject(){
        insert(A,"10112233","7654321");
        String token=reader().execute(tx->jdbc.queryForObject("SELECT pg_export_snapshot()",String.class));
        assertThat(token).matches("[0-9A-Fa-f-]+");
        writer().executeWithoutResult(w->assertThat(jdbc.update("UPDATE app.mr_archive SET sjh='7654322' WHERE id=?",A)).isEqualTo(1));
        assertThatThrownBy(()->reader().executeWithoutResult(tx->jdbc.execute("SET TRANSACTION SNAPSHOT '"+token+"'")))
            .isInstanceOf(DataAccessException.class).hasRootCauseInstanceOf(org.postgresql.util.PSQLException.class)
            .satisfies(e->assertThat(((org.postgresql.util.PSQLException)e.getCause()).getSQLState()).isEqualTo("22023"));
        reader().executeWithoutResult(tx->{
            jdbc.execute("SET LOCAL statement_timeout='50ms'");
            assertThatThrownBy(()->jdbc.queryForObject("SELECT pg_sleep(0.2)",Object.class)).isInstanceOf(DataAccessException.class)
                .satisfies(e->assertThat(((org.postgresql.util.PSQLException)e.getCause()).getSQLState()).isEqualTo("57014"));
            assertThatThrownBy(()->resolve("10112233","7654321")).isInstanceOf(DataAccessException.class)
                .satisfies(e->assertThat(((org.postgresql.util.PSQLException)e.getCause()).getSQLState()).isEqualTo("25P02"));
            tx.setRollbackOnly();
        });
        expect("10112233","7654321","NO_MATCH",null,0);
        expect("10112233","7654322","UNIQUE_MATCH",A,1);
        System.out.println("G02_EXPIRED invalid_import=1 timeout=1 aborted_read=1 fresh_resolver_cases=2");
    }
}
