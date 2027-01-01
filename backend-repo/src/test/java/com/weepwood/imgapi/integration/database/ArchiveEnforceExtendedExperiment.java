package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;
import static com.weepwood.imgapi.integration.database.ArchiveEnforceExtendedWorker.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveEnforceExtendedExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate owner;
    static final String W="mrr_w5_writer",L="mrr_w5_legacy",S="mrr_w5_scheduler";
    static final List<String> TABLES=List.of("mr_scan","mr_archive_box_record","mr_patient","mr_statistics","mr_archive");
    static final String G="app.mrr_test_w5_gate",T="app.mrr_test_w5_transition",C="app.mrr_test_w4_edit_command",E="app.mrr_test_w4_edit_event",V="app.mrr_test_w4_edit_revision",O="app.mrr_data_quality_repair_order",A="app.mrr_data_quality_repair_event";
    final Map<String,String> passwords=new HashMap<>();
    final List<Long> actors=new ArrayList<>();
    final List<Process> processes=new ArrayList<>();
    JdbcTemplate legacy,scheduler,writer;
    RuntimeContext root;
    boolean guarded;
    String data;
    long doctor,proposer,approver,box,patient,scanApply,boxApply,scanTarget,boxTarget,scanOrder,boxOrder;
    List<Entry> entries;
    @BeforeEach void setup() throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.w5.extended.synthetic")).isTrue();
        data=owner.queryForObject("SHOW data_directory",String.class);
        assertThat(data).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(owner.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String t:TABLES)assertThat(count("app."+t)).isZero();
        assertThat(count(O)).isZero();guarded=true;
        for(String resource:List.of("contracts/w4-unified-edit.sql","contracts/w5-enforce.sql"))
            owner.execute(new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8));
        owner.update("UPDATE "+G+" SET profile='EXTENDED' WHERE singleton AND mode='OFF'");
        writer=role(W);legacy=role(L);scheduler=role(S);
        for(String r:List.of(W,L,S))for(String t:TABLES)owner.execute("GRANT SELECT ON app."+t+" TO "+r);
        owner.execute("GRANT SELECT ON "+O+","+A+" TO "+L+","+S);
        owner.execute("GRANT UPDATE(pages,archive_id) ON app.mr_scan TO "+W);
        owner.execute("GRANT UPDATE(remark,updated_at,archive_id) ON app.mr_archive_box_record TO "+W);
        // PG16 table SHARE/SHARE ROW EXCLUSIVE locks need table-level privilege.
        // Master RLS denies all row updates; patient trigger freezes non-owned columns.
        owner.execute("GRANT UPDATE ON app.mr_archive,app.mr_patient TO "+W);
        owner.execute("ALTER TABLE app.mr_archive ENABLE ROW LEVEL SECURITY");
        owner.execute("CREATE POLICY w5_test_read_master ON app.mr_archive FOR SELECT TO "+W+","+L+","+S+" USING(true)");
        owner.execute("GRANT INSERT(bah,sjh,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei) ON app.mr_patient TO "+W);
        owner.execute("""
            CREATE FUNCTION app.w5_test_patient_guard() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              IF (to_jsonb(NEW)-'department'-'bingqu'-'chuangwei') IS DISTINCT FROM (to_jsonb(OLD)-'department'-'bingqu'-'chuangwei') THEN
                RAISE EXCEPTION 'protected patient fields' USING ERRCODE='42501';
              END IF;
              RETURN NEW;
            END $$;
            CREATE TRIGGER w5_test_patient_guard BEFORE UPDATE ON app.mr_patient
            FOR EACH ROW WHEN (current_user='mrr_w5_writer') EXECUTE FUNCTION app.w5_test_patient_guard();
            """);
        owner.execute("GRANT SELECT,INSERT,UPDATE ON "+C+","+V+" TO "+W);
        owner.execute("GRANT SELECT,INSERT ON "+E+" TO "+W);
        owner.execute("GRANT SELECT,UPDATE(status,applied_revision,updated_at) ON "+O+" TO "+W);
        owner.execute("GRANT SELECT,INSERT ON "+A+" TO "+W);
        for(String table:List.of("mr_patient","mrr_data_quality_repair_event")){
            String seq=owner.queryForObject("SELECT pg_get_serial_sequence(?, 'id')",String.class,"app."+table);
            assertThat(seq).matches("app\\.[a-z0-9_]+");owner.execute("GRANT USAGE ON SEQUENCE "+seq+" TO "+W);
        }
        owner.execute("GRANT SELECT(id,username,display_name,role_code,status,must_change_password,password_version,temporary_password_expires_at,last_login_at), UPDATE(last_login_at) ON app.mr_auth_user TO "+W);
        owner.execute("GRANT SELECT(code,name,permissions),UPDATE(description) ON app.mr_auth_role TO "+W);
        root=runtime(source(postgresqlUsername(),postgresqlPassword()),()->{});
        doctor=actor("DOCTOR");proposer=actor("ADMIN");approver=actor("ADMIN");
        box=owner.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no,status,remark) VALUES ('7634001','A','NORMAL','old') RETURNING id",Long.class);
        patient=owner.queryForObject("INSERT INTO app.mr_patient(bah,sjh,name,department) VALUES ('10340003','7940003','synthetic','old') RETURNING id",Long.class);
        scanApply=owner.queryForObject("INSERT INTO app.mr_scan(bah,filename,uploadflag,pages) VALUES ('7634002','synthetic.png',1,5) RETURNING id",Long.class);
        boxApply=owner.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no,status,remark) VALUES ('7634003','B','NORMAL','old') RETURNING id",Long.class);
        scanTarget=owner.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7634002') RETURNING id",Long.class);
        boxTarget=owner.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7634003') RETURNING id",Long.class);
        scanOrder=order(Family.SCAN,scanApply,"7634002");boxOrder=order(Family.BOX,boxApply,"7634003");
        entries=List.of(entry("box",doctor,Family.BOX,box,Action.EDIT,null),
            entry("scan-apply",approver,Family.SCAN,scanApply,Action.APPLY,scanOrder),
            entry("box-apply",approver,Family.BOX,boxApply,Action.APPLY,boxOrder),
            entry("patient-edit",doctor,Family.PATIENT,patient,Action.EDIT,null),
            entry("patient-create",doctor,Family.PATIENT,0,Action.CREATE_SOURCE,null),
            entry("crash",doctor,Family.PATIENT,0,Action.CREATE_SOURCE,null),
            entry("fresh",doctor,Family.PATIENT,0,Action.CREATE_SOURCE,null));
    }
    JdbcTemplate role(String name){
        String pw=UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");
        owner.execute("CREATE ROLE "+name+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD '"+pw+"'");
        passwords.put(name,pw);owner.execute("GRANT USAGE ON SCHEMA app TO "+name);
        var db=new JdbcTemplate(source(name,pw));
        assertThat(db.queryForObject("SELECT session_user::text",String.class)).isEqualTo(name);
        assertThat(db.queryForObject("SELECT NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class)).isTrue();
        return db;
    }
    long actor(String role){
        long id=owner.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-w5-extended-"+UUID.randomUUID(),role);
        actors.add(id);return id;
    }
    long order(Family family,long id,String bah){
        long run=owner.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','synthetic') RETURNING id",Long.class);
        String check=family==Family.SCAN?"SCAN_ARCHIVE_LINK_MISSING_ESTIMATED":"BOX_ARCHIVE_LINK_MISSING";
        long issue=owner.queryForObject("INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,detail) VALUES (?,?,'synthetic','WARNING',?,?,?,'synthetic') RETURNING id",Long.class,run,check,family.table,Long.toString(id),bah);
        as(proposer);long order=root.orders().propose(issue,proposer).id();
        as(approver);assertThat(root.orders().approve(order,approver).status()).isEqualTo("APPROVED");return order;
    }
    Entry entry(String label,long actor,Family f,long id,Action action,Long order){
        Version v=id==0?new Version(0,ABSENT):root.command().version(f,id);
        return new Entry(label,actor,new Command(UUID.randomUUID(),f,id,action,v.revision(),v.snapshot(),order,fields(label)));
    }
    @AfterEach void cleanup() throws Exception{
        AuthContext.clear();for(Process p:processes)if(p.isAlive()){p.destroyForcibly();p.waitFor(5,TimeUnit.SECONDS);}
        if(!guarded)return;
        owner.execute("DROP TRIGGER IF EXISTS w5_test_patient_guard ON app.mr_patient");
        owner.execute("DROP FUNCTION IF EXISTS app.w5_test_patient_guard()");
        owner.execute("DROP POLICY IF EXISTS w5_test_read_master ON app.mr_archive");
        owner.execute("ALTER TABLE app.mr_archive DISABLE ROW LEVEL SECURITY");
        owner.execute("DROP TABLE IF EXISTS "+T+","+G+","+E+","+C+","+V);
        owner.update("DELETE FROM "+A);owner.update("DELETE FROM "+O);
        owner.update("DELETE FROM app.mrr_data_quality_issue");owner.update("DELETE FROM app.mrr_data_quality_run");
        for(String t:TABLES)owner.update("DELETE FROM app."+t);
        for(long id:actors)owner.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
        for(String r:passwords.keySet()){owner.execute("DROP OWNED BY "+r);owner.execute("DROP ROLE "+r);}
    }
    long count(String t){return owner.queryForObject("SELECT count(*) FROM "+t,Long.class);}
    void denied(JdbcTemplate db,String sql){
        assertThatThrownBy(()->db.execute(sql)).isInstanceOf(org.springframework.dao.DataAccessException.class)
            .satisfies(e->{Throwable cause=e;while(cause!=null&&!(cause instanceof SQLException))cause=cause.getCause();
                assertThat(cause).isInstanceOfSatisfying(SQLException.class,x->assertThat(x.getSQLState()).isEqualTo("42501"));});
    }
    void oldPaths(){
        denied(legacy,"UPDATE app.mr_archive_box_record SET remark='bypass'");
        denied(scheduler,"UPDATE app.mr_scan SET archive_id=NULL");
        denied(legacy,"UPDATE "+O+" SET status='APPLIED'");
        denied(scheduler,"INSERT INTO app.mr_patient(bah) VALUES ('10349999')");
        denied(legacy,"UPDATE app.mr_patient SET department='bypass'");
        denied(scheduler,"UPDATE app.mr_archive SET bah='10349999'");
    }
    List<String> rows(String t){return owner.queryForList("SELECT to_jsonb(s)::text FROM "+t+" s ORDER BY id",String.class);}
    String child(String phase,int expected) throws Exception{
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        Path log=Files.createTempFile(Path.of(data).getParent(),"w5-extended-"+phase+"-",".log");
        var b=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Xms32m","-Xmx192m","-cp",cp,
            ArchiveEnforceExtendedWorker.class.getName(),phase);
        b.environment().put("MRR_W5_DATA",data);b.environment().put("MRR_W5_WRITER_PW",passwords.get(W));
        b.environment().put("MRR_W5_ENTRIES",String.join("\n",entries.stream().map(Entry::encode).toList()));
        b.redirectErrorStream(true).redirectOutput(log.toFile());Process p=b.start();processes.add(p);
        assertThat(p.waitFor(45,TimeUnit.SECONDS)).isTrue();
        String output=Files.readString(log);assertThat(p.exitValue()).as(output).isEqualTo(expected);
        System.out.printf("W5_EXTENDED_JVM phase=%s pid=%d exit=%d%n",phase,p.pid(),p.exitValue());
        return output;
    }
    @Test void expandedDomainsAndRealProcessCrashRecovery() throws Exception{
        var masters=rows("app.mr_archive");
        var statistics=rows("app.mr_statistics");
        oldPaths();assertThat(count(C)).isZero();
        // Real lock privilege does not imply permitted master mutation.
        assertThat(writer.update("UPDATE app.mr_archive SET bah='10349999'")).isZero();
        denied(writer,"UPDATE app.mr_patient SET bah='10349999'");
        denied(writer,"INSERT INTO app.mr_patient(bah,archive_id) VALUES ('10349999',"+scanTarget+")");
        denied(writer,"UPDATE app.mr_archive_box_record SET bah='10349999'");
        denied(writer,"UPDATE "+G+" SET mode='ENFORCE'");
        child("commit",0);oldPaths();
        assertThat(count(C)).isEqualTo(5);assertThat(count(E)).isEqualTo(10);
        assertThat(owner.queryForObject("SELECT remark FROM app.mr_archive_box_record WHERE id=?",String.class,box)).isEqualTo("synthetic-new");
        assertThat(owner.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanApply)).isEqualTo(scanTarget);
        assertThat(owner.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,boxApply)).isEqualTo(boxTarget);
        assertThat(owner.queryForList("SELECT status FROM "+O+" ORDER BY id",String.class)).containsExactly("APPLIED","APPLIED");
        assertThat(owner.queryForObject("SELECT count(*) FROM "+A+" WHERE action='APPLIED'",Long.class)).isEqualTo(2);
        assertThat(owner.queryForObject("SELECT department FROM app.mr_patient WHERE id=?",String.class,patient)).isEqualTo("synthetic-new");
        assertThat(count("app.mr_patient")).isEqualTo(2);
        assertThat(owner.queryForObject("SELECT count(*) FROM app.mr_patient WHERE archive_id IS NOT NULL",Long.class)).isZero();
        var committed=TABLES.stream().map(t->rows("app."+t)).toList();
        var audit=rows(A);
        child("replay",0);assertThat(count(C)).isEqualTo(5);assertThat(count(E)).isEqualTo(10);
        assertThat(TABLES.stream().map(t->rows("app."+t)).toList()).isEqualTo(committed);assertThat(rows(A)).isEqualTo(audit);
        child("crash",42);
        assertThat(count(C)).isEqualTo(6);assertThat(count(E)).isEqualTo(11);
        assertThat(owner.queryForObject("SELECT state FROM "+C+" WHERE operation_id=?",String.class,entries.get(5).command().operation())).isEqualTo("IN_PROGRESS");
        assertThat(TABLES.stream().map(t->rows("app."+t)).toList()).isEqualTo(committed);
        child("recover",0);oldPaths();
        assertThat(count(C)).isEqualTo(7);assertThat(count(E)).isEqualTo(14);
        assertThat(owner.queryForObject("SELECT count(*) FROM "+C+" WHERE state='COMMITTED'",Long.class)).isEqualTo(6);
        assertThat(owner.queryForObject("SELECT count(*) FROM "+C+" WHERE state='REJECTED' AND reason='RECOVERED_NO_COMMIT'",Long.class)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM app.mr_patient WHERE bah='10340005'",Long.class)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM app.mr_patient WHERE bah='10340006' AND archive_id IS NULL",Long.class)).isEqualTo(1);
        assertThat(rows("app.mr_archive")).isEqualTo(masters);assertThat(rows("app.mr_statistics")).isEqualTo(statistics);assertThat(rows(A)).isEqualTo(audit);
        assertThat(owner.queryForList("SELECT reason FROM "+T+" ORDER BY generation",String.class))
            .containsExactly("APPROVED_ENABLE","HEALTH_UNAVAILABLE","APPROVED_GAP_RECOVERY","APPROVED_RESET","APPROVED_ENABLE","MANUAL_OFF");
        var after=TABLES.stream().map(t->rows("app."+t)).toList();
        child("off",0);assertThat(TABLES.stream().map(t->rows("app."+t)).toList()).isEqualTo(after);
        assertThat(count(C)).isEqualTo(7);assertThat(count(E)).isEqualTo(14);
        System.out.println("W5_EXTENDED committed=6 replay=5 old_denied=18 writer_denied=4 master_rls_zero=1 jvm=5 crash=1 gap=1 recovered=1 pair=7 transition=6 off_blocked=7");
    }
    record FaultChild(Process process,Path marker,Path log){}
    FaultChild faultChild(String mode,Entry entry) throws Exception{
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        Path lab=Path.of(data).getParent();
        Path log=Files.createTempFile(lab,"w5-tx-"+mode+"-",".log");
        Path marker=lab.resolve("w5-marker-"+UUID.randomUUID());
        var b=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Xms32m","-Xmx192m","-cp",cp,ArchiveEnforceCrashWorker.class.getName(),mode);
        b.environment().put("MRR_W5_DATA",data);b.environment().put("MRR_W5_WRITER_PW",passwords.get(W));
        b.environment().put("MRR_W5_ENTRY",entry.encode());b.environment().put("MRR_W5_MARKER",marker.toString());
        b.redirectErrorStream(true).redirectOutput(log.toFile());
        Process p=b.start();processes.add(p);return new FaultChild(p,marker,log);
    }
    int waitInside(FaultChild c) throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<end){
            if(Files.exists(c.marker())&&Files.size(c.marker())>0){
                int pid=Integer.parseInt(Files.readString(c.marker()));
                if(Boolean.TRUE.equals(owner.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE pid=? AND usename='mrr_w5_writer'
                      AND xact_start IS NOT NULL AND query LIKE '%pg_sleep(60)%')
                    """,Boolean.class,pid)))return pid;
            }
            if(!c.process().isAlive())throw new AssertionError(Files.readString(c.log()));
            Thread.sleep(20);
        }
        throw new AssertionError("no live precommit transaction");
    }
    void waitGone(int pid) throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(System.nanoTime()<end){
            if(owner.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE pid=?",Long.class,pid)==0)return;
            Thread.sleep(20);
        }
        throw new AssertionError("backend not gone");
    }
    ArchiveEnforceGate freshGate() throws Exception{
        var ctrl=source(postgresqlUsername(),postgresqlPassword());
        var rt=runtime(source(W,passwords.get(W)),()->{});
        return new ArchiveEnforceGate(new JdbcTemplate(ctrl),new org.springframework.jdbc.datasource.DataSourceTransactionManager(ctrl),
            rt.command(),true,()->{},ArchiveEnforceGate.Profile.EXTENDED);
    }
    List<List<String>> facts(){return java.util.stream.Stream.concat(TABLES.stream().map(t->"app."+t),java.util.stream.Stream.of(O,A)).map(this::rows).toList();}
    void verifyPair(Entry e,String state){
        assertThat(owner.queryForList("SELECT phase,observation FROM "+E+" WHERE operation_id=? ORDER BY phase",e.command().operation()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",state));
    }
    void recoverAborted(Entry e,List<List<String>> before,long revisionCount) throws Exception{
        assertThat(facts()).isEqualTo(before);assertThat(count(V)).isEqualTo(revisionCount);
        assertThat(owner.queryForObject("SELECT state FROM "+C+" WHERE operation_id=?",String.class,e.command().operation())).isEqualTo("IN_PROGRESS");
        assertThat(owner.queryForList("SELECT phase FROM "+E+" WHERE operation_id=?",String.class,e.command().operation())).containsExactly("INTENT");
        var gate=freshGate();
        assertThat(run(gate,e)).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
        assertThat(gate.reset(true)).isFalse();
        assertThat(gate.recoverGap(e.command().operation(),false)).isFalse();
        assertThat(gate.recoverGap(e.command().operation(),true)).isTrue();
        assertThat(gate.recoverGap(e.command().operation(),true)).isFalse();
        verifyPair(e,"REJECTED");
        assertThat(gate.reset(true)).isTrue();assertThat(gate.enable(true)).isTrue();
        assertThat(run(gate,e)).isEqualTo(new Result("REJECTED","RECOVERED_NO_COMMIT"));
        assertThat(facts()).isEqualTo(before);assertThat(count(V)).isEqualTo(revisionCount);
    }

    void terminateChild(FaultChild c) throws Exception{
        // Only the child spawned by this test; no PID lookup or arbitrary process target.
        c.process().destroyForcibly();
        assertThat(c.process().waitFor(10,TimeUnit.SECONDS)).isTrue();
        assertThat(c.process().exitValue()).isNotZero();
        System.out.printf("W5_TX_KILL pid=%d exit=%d%n",c.process().pid(),c.process().exitValue());
    }
    void restartDb() throws Exception{
        Path expected=Path.of(Objects.requireNonNull(System.getenv("MRR_W5_RESTART_DATA"))).toRealPath();
        assertThat(Path.of(data).toRealPath()).isEqualTo(expected);
        assertThat(expected.getParent().getFileName().toString()).startsWith("mrr-it-");
        Path ctl=Path.of(Objects.requireNonNull(System.getenv("MRR_W5_RESTART_PG_CTL"))).toRealPath();
        assertThat(ctl.getFileName().toString()).isEqualTo("pg_ctl");
        var before=owner.queryForObject("SELECT pg_postmaster_start_time()::text",String.class);
        var out=Files.createTempFile(expected.getParent(),"w5-pg-restart-",".log");
        var process=new ProcessBuilder(ctl.toString(),"-D",expected.toString(),"-w","-t","30","restart","-m","immediate","-l",expected.getParent().resolve("postgres.log").toString())
            .redirectErrorStream(true).redirectOutput(out.toFile()).start();
        assertThat(process.waitFor(40,TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(Files.readString(out)).isZero();
        owner=new JdbcTemplate(source(postgresqlUsername(),postgresqlPassword()));
        assertThat(Path.of(owner.queryForObject("SHOW data_directory",String.class)).toRealPath()).isEqualTo(expected);
        assertThat(owner.queryForObject("SELECT pg_postmaster_start_time()::text",String.class)).isNotEqualTo(before);
        assertThat(owner.queryForObject("SHOW fsync",String.class)).isEqualTo("on");
        assertThat(owner.queryForObject("SHOW synchronous_commit",String.class)).isEqualTo("on");
        System.out.println("W5_TX_DB_RESTART immediate=1 start_time_changed=1 fsync=on synchronous_commit=on");
    }

    @Test void midTransactionKillDatabaseRestartAndUnknownCommitReconciliation() throws Exception{
        owner=new JdbcTemplate(source(postgresqlUsername(),postgresqlPassword()));
        assertThat(owner.queryForObject("SHOW synchronous_commit",String.class)).isEqualTo("on");
        assertThat(owner.queryForObject("SHOW fsync",String.class)).isEqualTo("on");
        assertThat(freshGate().enable(true)).isTrue();
        var before=facts();long rev=count(V);
        for(Entry e:List.of(entries.get(0),entries.get(1))){
            FaultChild child=faultChild("mid",e);int pid=waitInside(child);
            assertThat(facts()).isEqualTo(before);
            assertThat(count(V)).isEqualTo(rev);
            terminateChild(child);waitGone(pid);
            recoverAborted(e,before,rev);
        }
        Entry patientCrash=entries.get(4);
        FaultChild mid=faultChild("mid",patientCrash);int pid=waitInside(mid);
        assertThat(facts()).isEqualTo(before);
        restartDb();
        if(mid.process().isAlive())terminateChild(mid);
        else assertThat(mid.process().exitValue()).isNotZero();
        waitGone(pid);
        recoverAborted(patientCrash,before,rev);
        assertThat(count(C)).isEqualTo(3);assertThat(count(E)).isEqualTo(6);
        for(Entry e:List.of(entries.get(2),entries.get(6))){
            FaultChild ack=faultChild("ack",e);
            assertThat(ack.process().waitFor(25,TimeUnit.SECONDS)).isTrue();
            String log=Files.readString(ack.log());
            assertThat(ack.process().exitValue()).as(log).isZero();
            assertThat(log).contains("actual_commit_returned=1 caller_unknown=1");
            assertThat(owner.queryForObject("SELECT state FROM "+C+" WHERE operation_id=?",String.class,e.command().operation())).isEqualTo("COMMITTED");
            verifyPair(e,"COMMITTED");
            var committed=facts();long revision=count(V),events=count(E),commands=count(C);
            if(e.label().equals("box-apply"))restartDb();
            assertThat(facts()).isEqualTo(committed);
            var gate=freshGate();
            assertThat(gate.state().latched()).isTrue();
            assertThat(gate.recoverGap(e.command().operation(),true)).isFalse();
            assertThat(run(gate,e)).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
            assertThat(gate.reset(true)).isTrue();assertThat(gate.enable(true)).isTrue();
            assertThat(run(gate,e).state()).isEqualTo("COMMITTED");
            assertThat(facts()).isEqualTo(committed);assertThat(count(V)).isEqualTo(revision);
            assertThat(count(E)).isEqualTo(events);assertThat(count(C)).isEqualTo(commands);
        }
        assertThat(owner.queryForList("SELECT status FROM "+O+" ORDER BY id",String.class)).containsExactly("APPROVED","APPLIED");
        assertThat(owner.queryForObject("SELECT count(*) FROM "+A+" WHERE action='APPLIED'",Long.class)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scanApply)).isNull();
        assertThat(owner.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE id=?",Long.class,boxApply)).isEqualTo(boxTarget);
        assertThat(owner.queryForObject("SELECT remark FROM app.mr_archive_box_record WHERE id=?",String.class,box)).isEqualTo("old");
        assertThat(owner.queryForObject("SELECT count(*) FROM app.mr_patient WHERE bah='10340004'",Long.class)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM app.mr_patient WHERE bah='10340006' AND archive_id IS NULL",Long.class)).isEqualTo(1);
        assertThat(rows("app.mr_archive")).isEqualTo(before.get(4));assertThat(rows("app.mr_statistics")).isEqualTo(before.get(3));
        assertThat(count(C)).isEqualTo(5);assertThat(count(E)).isEqualTo(10);assertThat(count(V)).isEqualTo(1);
        assertThat(freshGate().off().mode()).isEqualTo("OFF");oldPaths();
        System.out.println("W5_TX_RECOVERY mid_kill=2 mid_db_restart=1 postcommit_db_restart=1 aborted=3 recovered=3 ack_unknown=2 committed=2 replay=2 pairs=5 business_residue=0 duplicate=0 old_denied=6");
    }

}
