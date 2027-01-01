package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.*;
import javax.sql.DataSource;
import java.sql.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveLegacyBypassExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate owner;
    @Autowired SqlSessionFactory sessions;
    static final String DIRECT="mrr_w4_direct",LEGACY="mrr_w4_legacy",SCHEDULER="mrr_w4_scheduler",AUDITOR="mrr_w4_collector";
    static final List<String> ROLES=List.of(DIRECT,LEGACY,SCHEDULER,AUDITOR);
    static final List<String> TABLES=List.of("mr_scan","mr_archive_box_record","mr_statistics","mr_patient","mr_archive");
    static final String LEDGER="app.mrr_test_w4_bypass_event";
    final Map<String,DataSource> sources=new HashMap<>();
    final Set<String> created=new HashSet<>();
    Path log;
    boolean guarded;
    int scan;
    long box,patient,statistics,master;
    record Event(String session,int pid,String role,int ordinal){}
    @FunctionalInterface interface Attempt {void run(Connection c) throws Exception;}
    @BeforeEach void setup() throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.w4.bypass.synthetic")).isTrue();
        String data=owner.queryForObject("SHOW data_directory",String.class);
        assertThat(data).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(owner.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        assertThat(owner.queryForObject("SHOW log_line_prefix",String.class)).isEqualTo("MRR_BYPASS|%p|%u|%c|%e| ");
        assertThat(owner.queryForObject("SHOW log_min_error_statement",String.class)).isEqualTo("panic");
        log=Path.of(data).getParent().resolve("postgres.log");
        assertThat(Files.isRegularFile(log)).isTrue();
        for(String t:TABLES)assertThat(count("app."+t)).isZero();
        guarded=true;
        owner.execute(new ClassPathResource("contracts/w4-bypass-ledger.sql").getContentAsString(StandardCharsets.UTF_8));
        // No production changes: disposable cluster only. Deny PUBLIC function
        // execution, including old write helpers, and schema object creation.
        owner.execute("REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA app FROM PUBLIC");
        owner.execute("REVOKE CREATE ON SCHEMA app,public FROM PUBLIC");
        for(String role:ROLES){
            String password=UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");
            owner.execute("CREATE ROLE "+role+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD '"+password+"'");
            created.add(role);
            var ds=new DriverManagerDataSource(postgresqlJdbcUrl(),role,password);
            ds.setDriverClassName("org.postgresql.Driver");sources.put(role,ds);
            owner.execute("GRANT USAGE ON SCHEMA app TO "+role);
            var jdbc=new JdbcTemplate(ds);
            assertThat(jdbc.queryForObject("SELECT session_user::text",String.class)).isEqualTo(role);
            assertThat(jdbc.queryForObject("SELECT current_user::text",String.class)).isEqualTo(role);
            assertThat(jdbc.queryForObject("SELECT NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_auth_members WHERE member=(SELECT oid FROM pg_roles WHERE rolname=current_user)",Long.class)).isZero();
            if(!role.equals(AUDITOR)){
                for(String table:TABLES)owner.execute("GRANT SELECT ON app."+table+" TO "+role);
                owner.execute("GRANT SELECT ON "+LEDGER+" TO "+role); // test tamper attempts even with read access
            }
        }
        owner.execute("GRANT INSERT ON "+LEDGER+" TO "+AUDITOR);
        master=owner.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10320001','7920001') RETURNING id",Long.class);
        scan=owner.queryForObject("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,uploadflag,btype,pages) VALUES (?,'10320001','7920001','synthetic.png',1,0,5) RETURNING id",Integer.class,master);
        box=owner.queryForObject("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no,status) VALUES (?,'10320001','7920001','A','NORMAL') RETURNING id",Long.class,master);
        patient=owner.queryForObject("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,'10320001','7920001','synthetic') RETURNING id",Long.class,master);
        statistics=owner.queryForObject("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) VALUES (?,'10320001','7920001',5) RETURNING id",Long.class,master);
    }
    @AfterEach void cleanup(){
        if(!guarded)return;
        owner.execute("DROP TABLE IF EXISTS "+LEDGER);
        for(String table:TABLES)owner.update("DELETE FROM app."+table);
        for(String role:created){owner.execute("DROP OWNED BY "+role);owner.execute("DROP ROLE "+role);}
        // PUBLIC ACL revocations intentionally survive only in this disposable,
        // dedicated one-class cluster; never run this class against a shared DB.
    }
    long count(String table){return owner.queryForObject("SELECT count(*) FROM "+table,Long.class);}
    Map<String,List<String>> snapshot(){
        var m=new TreeMap<String,List<String>>();
        for(String t:TABLES)m.put(t,owner.queryForList("SELECT to_jsonb(s)::text FROM app."+t+" s ORDER BY id",String.class));
        return m;
    }
    static String state(Throwable e){
        for(Throwable t=e;t!=null;t=t.getCause())if(t instanceof SQLException sql)return sql.getSQLState();
        return null;
    }
    static void sql(Connection c,String command) throws SQLException{
        try(var statement=c.createStatement()){statement.execute(command);}
    }
    String readLog() throws Exception{
        assertThat(Files.size(log)).isLessThan(8L*1024*1024);
        return Files.readString(log,StandardCharsets.UTF_8);
    }
    Event detect(String role,int pid,String before) throws Exception{
        // Parse server-generated role/PID/session/SQLSTATE only, never error or SQL text.
        var pattern=Pattern.compile("(?m)^MRR_BYPASS\\|"+pid+"\\|"+role+"\\|([0-9a-f]+[.][0-9a-f]+)\\|42501\\| ");
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        do{
            String all=readLog();
            assertThat(all).startsWith(before);
            var matcher=pattern.matcher(all.substring(before.length()));
            if(matcher.find()){
                String session=matcher.group(1);
                assertThat(matcher.find()).as("one denied statement per session").isFalse();
                return new Event(session,pid,role,1);
            }
            Thread.sleep(20);
        }while(System.nanoTime()<deadline);
        throw new AssertionError("server denial not observed");
    }
    Event denied(String role,Attempt attempt) throws Exception{
        String before=readLog();
        int pid;
        try(Connection c=sources.get(role).getConnection()){
            c.setAutoCommit(false);
            try(var st=c.createStatement();var rs=st.executeQuery("SELECT pg_backend_pid(),session_user,current_user")){
                assertThat(rs.next()).isTrue();pid=rs.getInt(1);
                assertThat(rs.getString(2)).isEqualTo(role);assertThat(rs.getString(3)).isEqualTo(role);
            }
            try{
                attempt.run(c);
                throw new AssertionError("bypass unexpectedly succeeded");
            }catch(Exception e){if(!"42501".equals(state(e)))throw new AssertionError("expected PostgreSQL permission denial",e);}
            finally{if(!c.isClosed())c.rollback();}
        }
        return detect(role,pid,before);
    }
    int append(Event e){
        return new JdbcTemplate(sources.get(AUDITOR)).update("INSERT INTO "+LEDGER+" VALUES (?,?,?,?,'42501') ON CONFLICT DO NOTHING",e.session,e.pid,e.role,e.ordinal);
    }
    // Legacy SQL executes through real MyBatis mapped statements on the
    // restricted login connection; never use the owner Spring datasource.
    void mapped(Connection c,java.util.function.Consumer<org.apache.ibatis.session.SqlSession> call){
        var config=sessions.getConfiguration();
        var tx=new org.apache.ibatis.transaction.jdbc.JdbcTransaction(c);
        var executor=config.newExecutor(tx,org.apache.ibatis.session.ExecutorType.SIMPLE);
        try(var session=new org.apache.ibatis.session.defaults.DefaultSqlSession(config,executor,false)){call.accept(session);}
    }
    @Test void independentLoginBypassMatrixAndDatabaseLogEvidence() throws Exception{
        var before=snapshot();
        var events=new ArrayList<Event>();
        for(String role:List.of(DIRECT,LEGACY,SCHEDULER)){
            var read=new JdbcTemplate(sources.get(role));
            for(String table:TABLES)assertThat(read.queryForObject("SELECT count(*) FROM app."+table,Long.class)).isEqualTo(1);
        }
        for(String table:TABLES){
            events.add(denied(DIRECT,c->sql(c,"UPDATE app."+table+" SET bah='10329999'")));
            events.add(denied(DIRECT,c->sql(c,"DELETE FROM app."+table)));
            events.add(denied(DIRECT,c->sql(c,"INSERT INTO app."+table+"(bah) VALUES ('10329999')")));
        }
        for(String stmt:List.of(
                "TRUNCATE app.mr_scan",
                "ALTER TABLE app.mr_scan DISABLE TRIGGER ALL",
                "SET session_replication_role=replica",
                "SET ROLE "+AUDITOR,
                "CREATE TABLE app.synthetic_bypass(x int)",
                "SELECT app.resolve_archive_id('10329999','7929999',true)",
                "SELECT * FROM app.backfill_scan_archive_ids(0,1)",
                "UPDATE "+LEDGER+" SET sqlstate='42501'",
                "DELETE FROM "+LEDGER,
                "INSERT INTO "+LEDGER+" VALUES ('a.b',1,'mrr_w4_direct',1,'42501')")){
            events.add(denied(DIRECT,c->sql(c,stmt)));
        }
        int direct=events.size();
        // Actual legacy mapper paths; a changed or stale client cannot escape SQL ACL.
        events.add(denied(LEGACY,c->mapped(c,s->s.getMapper(ScanMapper.class).updateImageType(scan,1))));
        events.add(denied(LEGACY,c->mapped(c,s->s.getMapper(ScanMapper.class).softDeleteById(scan))));
        events.add(denied(LEGACY,c->sql(c,"UPDATE app.mr_scan SET bah='10329999' WHERE id="+scan)));
        events.add(denied(LEGACY,c->mapped(c,s->s.getMapper(ArchiveBoxRecordMapper.class).deleteById(box))));
        events.add(denied(LEGACY,c->sql(c,"UPDATE app.mr_patient SET department='synthetic-bypass' WHERE id="+patient)));
        events.add(denied(LEGACY,c->sql(c,"UPDATE app.mr_statistics SET pages=99 WHERE id="+statistics)));
        int legacy=events.size()-direct;
        // Actual mutation mapper calls used by background classification and migration.
        events.add(denied(SCHEDULER,c->mapped(c,s->s.getMapper(ClassificationMapper.class).change(scan,1,0))));
        events.add(denied(SCHEDULER,c->mapped(c,s->s.getMapper(ScanMapper.class).recoverInterruptedMigrations())));
        events.add(denied(SCHEDULER,c->mapped(c,s->s.getMapper(ScanMapper.class).markMigrationWaitingSjh(scan))));
        events.add(denied(SCHEDULER,c->sql(c,"SELECT * FROM app.backfill_scan_archive_ids(0,1)")));
        int scheduler=events.size()-direct-legacy;
        assertThat(snapshot()).isEqualTo(before);
        assertThat(count(LEDGER)).isZero();
        // Real collector failure: DB denial already durable in log, no fake audit.
        owner.execute("ALTER TABLE "+LEDGER+" ADD CONSTRAINT mrr_test_w4_collector_fault CHECK (ordinal<>1)");
        assertThatThrownBy(()->append(events.getFirst())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(count(LEDGER)).isZero();assertThat(snapshot()).isEqualTo(before);
        owner.execute("ALTER TABLE "+LEDGER+" DROP CONSTRAINT mrr_test_w4_collector_fault");
        // Normalize independently detected records, then replay them idempotently.
        for(Event event:events)assertThat(append(event)).isEqualTo(1);
        for(Event event:events)assertThat(append(event)).isZero();
        assertThat(count(LEDGER)).isEqualTo(events.size());
        assertThat(owner.queryForList("SELECT login_role,count(*) AS n FROM "+LEDGER+" GROUP BY login_role ORDER BY login_role"))
            .containsExactly(Map.of("login_role",DIRECT,"n",(long)direct),Map.of("login_role",LEGACY,"n",(long)legacy),Map.of("login_role",SCHEDULER,"n",(long)scheduler));
        var collector=new JdbcTemplate(sources.get(AUDITOR));
        for(String cmd:List.of("UPDATE "+LEDGER+" SET ordinal=2","DELETE FROM "+LEDGER,"TRUNCATE "+LEDGER,"UPDATE app.mr_scan SET pages=99"))
            assertThatThrownBy(()->collector.execute(cmd)).satisfies(e->assertThat(state(e)).isEqualTo("42501"));
        assertThat(snapshot()).isEqualTo(before);
        assertThat(count(LEDGER)).isEqualTo(events.size());
        System.out.printf("W4_BYPASS direct=%d legacy=%d scheduler=%d denied=%d server_detected=%d ledger=%d replay_duplicates=0 collector_failure=1 collector_acl_reject=4 business_changes=0%n",direct,legacy,scheduler,events.size(),events.size(),count(LEDGER));
    }
}
