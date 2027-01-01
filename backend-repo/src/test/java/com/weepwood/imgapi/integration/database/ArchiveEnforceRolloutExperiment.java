package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveEnforceRolloutExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate owner;
    @Autowired PlatformTransactionManager manager;
    static final String WRITER="mrr_w5_writer",LEGACY="mrr_w5_legacy",SCHEDULER="mrr_w5_scheduler";
    static final List<String> TABLES=List.of("mr_scan","mr_archive_box_record","mr_statistics","mr_patient","mr_archive");
    static final String GATE="app.mrr_test_w5_gate",TRANSITIONS="app.mrr_test_w5_transition",
        COMMAND="app.mrr_test_w4_edit_command",EVENT="app.mrr_test_w4_edit_event",REVISION="app.mrr_test_w4_edit_revision";
    final Set<String> created=new HashSet<>();
    JdbcTemplate writer,legacy,scheduler;
    ArchiveUnifiedEditCommand command;
    ArchiveEnforceGate gate;
    boolean guarded;
    long actor,nurse;
    int scan;
    @BeforeEach void setup() throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.w5.enforce.synthetic")).isTrue();
        assertThat(owner.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(owner.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String t:TABLES)assertThat(count("app."+t)).isZero();
        guarded=true;
        for(String resource:List.of("contracts/w4-unified-edit.sql","contracts/w5-enforce.sql"))
            owner.execute(new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8));
        // Preserve production migration ACLs; these are independent synthetic login roles.
        var writerDs=role(WRITER);writer=new JdbcTemplate(writerDs);
        legacy=new JdbcTemplate(role(LEGACY));scheduler=new JdbcTemplate(role(SCHEDULER));
        for(String role:List.of(WRITER,LEGACY,SCHEDULER))
            for(String table:TABLES)owner.execute("GRANT SELECT ON app."+table+" TO "+role);
        owner.execute("GRANT UPDATE(pages) ON app.mr_scan TO "+WRITER);
        owner.execute("GRANT SELECT,INSERT,UPDATE ON "+COMMAND+","+REVISION+" TO "+WRITER);
        owner.execute("GRANT SELECT,INSERT ON "+EVENT+" TO "+WRITER);
        // PostgreSQL row-locking SELECT requires UPDATE on at least one column.
        // Grant only non-authorization columns; this remains a test-only role.
        owner.execute("GRANT SELECT(id,username,display_name,role_code,status,must_change_password,password_version,temporary_password_expires_at,last_login_at), UPDATE(last_login_at) ON app.mr_auth_user TO "+WRITER);
        owner.execute("GRANT SELECT(code,name,permissions),UPDATE(description) ON app.mr_auth_role TO "+WRITER);
        var config=new org.apache.ibatis.session.Configuration();
        config.addMapper(AuthUserMapper.class);config.addMapper(AuthRoleMapper.class);
        var factory=new SqlSessionFactoryBean();factory.setDataSource(writerDs);factory.setConfiguration(config);
        var session=new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var access=new MedicalAccess(session.getMapper(AuthUserMapper.class),session.getMapper(AuthRoleMapper.class));
        command=new ArchiveUnifiedEditCommand(writer,access,null,new DataSourceTransactionManager(writerDs),true);
        gate=new ArchiveEnforceGate(owner,manager,command,true,()->{});
        actor=actor("DOCTOR");nurse=actor("NURSE");as(actor);
        long master=owner.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10330001','7930001') RETURNING id",Long.class);
        scan=owner.queryForObject("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,uploadflag,pages) VALUES (?,'10330001','7930001','synthetic.png',1,5) RETURNING id",Integer.class,master);
    }
    DriverManagerDataSource role(String role){
        String pw=UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");
        owner.execute("CREATE ROLE "+role+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD '"+pw+"'");
        created.add(role);owner.execute("GRANT USAGE ON SCHEMA app TO "+role);
        var source=new DriverManagerDataSource(postgresqlJdbcUrl(),role,pw);source.setDriverClassName("org.postgresql.Driver");
        var db=new JdbcTemplate(source);
        assertThat(db.queryForObject("SELECT session_user::text",String.class)).isEqualTo(role);
        assertThat(db.queryForObject("SELECT current_user::text",String.class)).isEqualTo(role);
        assertThat(db.queryForObject("SELECT NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class)).isTrue();
        return source;
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        owner.execute("DROP TABLE IF EXISTS "+TRANSITIONS+","+GATE+","+EVENT+","+COMMAND+","+REVISION);
        for(String t:TABLES)owner.update("DELETE FROM app."+t);
        for(long id:new long[]{actor,nurse})if(id>0)owner.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
        for(String r:created){owner.execute("DROP OWNED BY "+r);owner.execute("DROP ROLE "+r);}
    }
    long actor(String role){return owner.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-w5-"+UUID.randomUUID(),role);}
    void as(long id){var a=new AuthSession();a.setId(id);AuthContext.setCurrentUser(a);}
    long count(String t){return owner.queryForObject("SELECT count(*) FROM "+t,Long.class);}
    int pages(){return owner.queryForObject("SELECT pages FROM app.mr_scan WHERE id=?",Integer.class,scan);}
    Command edit(String value){
        var v=command.version(Family.SCAN,scan);
        return new Command(UUID.randomUUID(),Family.SCAN,scan,Action.EDIT,v.revision(),v.snapshot(),null,Map.of("pages",value));
    }
    void denied(JdbcTemplate db,String sql){
        assertThatThrownBy(()->db.execute(sql)).isInstanceOf(org.springframework.dao.DataAccessException.class)
            .satisfies(e->{Throwable cause=e;while(cause!=null&&!(cause instanceof SQLException))cause=cause.getCause();
                assertThat(cause).isInstanceOfSatisfying(SQLException.class,x->assertThat(x.getSQLState()).isEqualTo("42501"));});
    }
    List<String> transitions(){return owner.queryForList("SELECT reason FROM "+TRANSITIONS+" ORDER BY generation",String.class);}
    void pair(Command c,String terminal){
        assertThat(owner.queryForList("SELECT phase,observation FROM "+EVENT+" WHERE operation_id=? ORDER BY phase",c.operation()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",terminal));
    }
    void oldPaths(){
        denied(legacy,"UPDATE app.mr_scan SET pages=99 WHERE id="+scan);
        denied(scheduler,"UPDATE app.mr_scan SET btype=1 WHERE id="+scan);
        denied(legacy,"INSERT INTO app.mr_archive(bah,sjh) VALUES ('10339999','7939999')");
    }
    @Test void defaultOffApprovedEnforceAndFrozenRollback(){
        var c=edit("9");var before=owner.queryForObject("SELECT (to_jsonb(s)-'pages')::text FROM app.mr_scan s WHERE id=?",String.class,scan);
        assertThat(new ArchiveEnforceGate(owner,manager,command).enable(true)).isFalse();
        assertThat(gate.state()).isEqualTo(new ArchiveEnforceGate.State("OFF",false,0));
        assertThat(gate.run(c)).isEqualTo(new Result("OFF","DISABLED"));
        assertThat(gate.enable(false)).isFalse();oldPaths();assertThat(count(COMMAND)).isZero();
        assertThat(gate.enable(true)).isTrue();
        oldPaths();
        denied(writer,"UPDATE app.mr_scan SET bah='10339999' WHERE id="+scan);
        denied(writer,"UPDATE app.mr_archive SET bah='10339999'");
        denied(writer,"UPDATE "+GATE+" SET mode='OFF'");
        as(nurse);assertThat(gate.run(c)).isEqualTo(new Result("REJECTED","AUTHORIZATION"));
        as(actor);
        var outside=new Command(UUID.randomUUID(),Family.BOX,1,Action.EDIT,0,ABSENT,null,Map.of("remark","synthetic"));
        assertThat(gate.run(outside)).isEqualTo(new Result("REJECTED","DOMAIN_NOT_APPROVED"));
        assertThat(gate.run(c)).isEqualTo(new Result("COMMITTED","APPLIED"));pair(c,"COMMITTED");
        assertThat(pages()).isEqualTo(9);assertThat(gate.run(c)).isEqualTo(new Result("COMMITTED","APPLIED"));
        assertThat(count(COMMAND)).isEqualTo(1);assertThat(count(EVENT)).isEqualTo(2);
        assertThat(gate.off()).isEqualTo(new ArchiveEnforceGate.State("OFF",false,2));
        assertThat(gate.run(edit("10"))).isEqualTo(new Result("OFF","DISABLED"));oldPaths();
        assertThat(pages()).isEqualTo(9);
        assertThat(owner.queryForObject("SELECT (to_jsonb(s)-'pages')::text FROM app.mr_scan s WHERE id=?",String.class,scan)).isEqualTo(before);
        assertThat(transitions()).containsExactly("APPROVED_ENABLE","MANUAL_OFF");
        System.out.println("W5_ROLLOUT candidate_commit=1 replay=1 old_denied=9 writer_denied=3 role_denied=1 domain_denied=1 transitions=2 off_preserved=1");
    }
    @Test void outcomeFailureTripsAndRetainsGapWithoutFallback(){
        assertThat(gate.enable(true)).isTrue();
        var c=edit("10");
        owner.execute("ALTER TABLE "+EVENT+" ADD CONSTRAINT w5_outcome_fault CHECK(phase<>'OUTCOME')");
        assertThat(gate.run(c)).isEqualTo(new Result("UNAVAILABLE","OUTCOME_UNKNOWN"));
        assertThat(gate.state()).isEqualTo(new ArchiveEnforceGate.State("OFF",true,2));
        assertThat(pages()).isEqualTo(5);assertThat(count(REVISION)).isZero();
        assertThat(owner.queryForList("SELECT phase FROM "+EVENT,String.class)).containsExactly("INTENT");
        assertThat(owner.queryForObject("SELECT state FROM "+COMMAND,String.class)).isEqualTo("IN_PROGRESS");
        owner.execute("ALTER TABLE "+EVENT+" DROP CONSTRAINT w5_outcome_fault");
        assertThat(gate.run(c)).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
        assertThat(gate.run(edit("11"))).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
        assertThat(gate.enable(true)).isFalse();assertThat(gate.reset(true)).isFalse();
        oldPaths();assertThat(count(COMMAND)).isEqualTo(1);assertThat(pages()).isEqualTo(5);
        assertThat(transitions()).containsExactly("APPROVED_ENABLE","EXECUTION_FAULT");
        System.out.println("W5_OUTCOME fault=1 rollback=1 gap=1 retry_blocked=2 reset_blocked=1 old_denied=3");
    }
    @Test void intentFailureRequiresManualResetAndFreshEnable(){
        assertThat(gate.enable(true)).isTrue();
        var c=edit("8");
        owner.execute("ALTER TABLE "+EVENT+" ADD CONSTRAINT w5_intent_fault CHECK(phase<>'INTENT')");
        assertThat(gate.run(c)).isEqualTo(new Result("UNAVAILABLE","OUTCOME_UNKNOWN"));
        assertThat(count(COMMAND)).isZero();assertThat(count(EVENT)).isZero();assertThat(pages()).isEqualTo(5);
        owner.execute("ALTER TABLE "+EVENT+" DROP CONSTRAINT w5_intent_fault");
        assertThat(gate.enable(true)).isFalse();assertThat(gate.reset(false)).isFalse();
        assertThat(gate.reset(true)).isTrue();
        assertThat(gate.run(c)).isEqualTo(new Result("OFF","DISABLED"));
        assertThat(gate.enable(true)).isTrue();
        assertThat(gate.run(c)).isEqualTo(new Result("COMMITTED","APPLIED"));pair(c,"COMMITTED");
        assertThat(pages()).isEqualTo(8);
        assertThat(transitions()).containsExactly("APPROVED_ENABLE","EXECUTION_FAULT","APPROVED_RESET","APPROVED_ENABLE");
        System.out.println("W5_INTENT fault=1 admission_residue=0 reset=1 fresh_enable=1 commit=1 transitions=4");
    }
    @Test void preexistingAuditGapAndPrivilegeDriftFailClosed(){
        assertThat(gate.enable(true)).isTrue();
        var op=UUID.randomUUID();
        owner.update("INSERT INTO "+COMMAND+" VALUES (?,? ,?,'IN_PROGRESS','ADMITTED')",op,actor,"a".repeat(64));
        owner.update("INSERT INTO "+EVENT+" VALUES (?,'INTENT','ADMITTED')",op);
        assertThat(gate.run(edit("9"))).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
        assertThat(pages()).isEqualTo(5);assertThat(count(COMMAND)).isEqualTo(1);
        assertThat(gate.reset(true)).isFalse();
        assertThat(transitions()).containsExactly("APPROVED_ENABLE","HEALTH_UNAVAILABLE");
        // Explicit synthetic terminal repair, never inferred in gate.
        owner.update("UPDATE "+COMMAND+" SET state='REJECTED',reason='SYNTHETIC_RECOVERY' WHERE operation_id=?",op);
        owner.update("INSERT INTO "+EVENT+" VALUES (?,'OUTCOME','REJECTED')",op);
        assertThat(gate.reset(true)).isTrue();
        owner.execute("GRANT UPDATE(pages) ON app.mr_scan TO "+LEGACY);
        assertThat(gate.enable(true)).isFalse();
        owner.execute("REVOKE UPDATE(pages) ON app.mr_scan FROM "+LEGACY);
        assertThat(gate.enable(true)).isTrue();
        owner.execute("GRANT UPDATE(pages) ON app.mr_scan TO "+LEGACY);
        assertThat(gate.run(edit("9"))).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
        owner.execute("REVOKE UPDATE(pages) ON app.mr_scan FROM "+LEGACY);
        assertThat(gate.state().latched()).isTrue();
        assertThat(pages()).isEqualTo(5);assertThat(count(COMMAND)).isEqualTo(1);oldPaths();
        System.out.println("W5_HEALTH gap_trip=1 privilege_enable_denied=1 privilege_drift_trip=1 old_denied=3 candidate_commit=0");
    }
    @Test void offWaitsForAdmittedCommandAndPreservesCommit() throws Exception{
        assertThat(gate.enable(true)).isTrue();
        var c=edit("12");
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var paused=new ArchiveEnforceGate(owner,manager,command,true,()->{
            entered.countDown();try{if(!release.await(6,TimeUnit.SECONDS))throw new IllegalStateException("barrier");}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
        });
        var pool=Executors.newFixedThreadPool(2);
        try{
            var write=pool.submit(()->{as(actor);try{return paused.run(c);}finally{AuthContext.clear();}});
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            var off=pool.submit(()->gate.off());
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            boolean waiting=false;
            while(System.nanoTime()<deadline){
                waiting=Boolean.TRUE.equals(owner.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE pid<>pg_backend_pid()
                     AND wait_event_type='Lock' AND query LIKE '%mrr_test_w5_gate%FOR UPDATE%')
                    """,Boolean.class));
                if(waiting)break;
                Thread.sleep(20);
            }
            assertThat(waiting).isTrue();assertThat(off.isDone()).isFalse();
            release.countDown();
            assertThat(write.get(10,TimeUnit.SECONDS)).isEqualTo(new Result("COMMITTED","APPLIED"));
            assertThat(off.get(10,TimeUnit.SECONDS)).isEqualTo(new ArchiveEnforceGate.State("OFF",false,2));
            pair(c,"COMMITTED");assertThat(pages()).isEqualTo(12);
            assertThat(gate.run(edit("13"))).isEqualTo(new Result("OFF","DISABLED"));
            assertThat(count(COMMAND)).isEqualTo(1);
        }finally{release.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(15,TimeUnit.SECONDS)).isTrue();}
        System.out.println("W5_DRAIN real_lock_wait=1 admitted_commit=1 off_after_commit=1 new_blocked=1");
    }
}
