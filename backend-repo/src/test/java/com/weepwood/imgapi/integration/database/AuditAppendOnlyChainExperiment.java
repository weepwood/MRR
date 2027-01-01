package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.*;

/** Disposable PG16 only. No production DDL, roles, or audit writers are changed. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class AuditAppendOnlyChainExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate owner;
    @Autowired DataSource ds;
    static final String APP="mrr_w3_test_audit_app", READER="mrr_w3_test_audit_reader";
    static final String ZERO="0".repeat(64), BAD="f".repeat(64);
    static final List<String> LEDGERS=List.of("w2","medical");
    JdbcTemplate app,reader;
    DataSource appDs,readerDs;
    boolean guarded,appCreated,readerCreated;
    record Anchor(long seq,String digest) {}
    record Verdict(boolean valid,String reason) {}
    record Entry(long seq,String key,String actualKey,String previous,String digest,String canonical) {}

    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.w3.audit.synthetic")).isTrue();
        assertThat(owner.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(owner.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        assertThat(owner.queryForObject("SELECT count(*) FROM app.medical_audit_event",Long.class)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname IN (?,?)",Long.class,APP,READER)).isZero();
        guarded=true;
        new ResourceDatabasePopulator(new ClassPathResource("contracts/w2-isolated-command-schema.sql")).execute(ds);
        var script=new ResourceDatabasePopulator(new ClassPathResource("contracts/w3-isolated-audit-chain.sql"));
        script.setSeparator("^^^");script.execute(ds);
        appDs=role(APP);appCreated=true;
        readerDs=role(READER);readerCreated=true;
        app=new JdbcTemplate(appDs);reader=new JdbcTemplate(readerDs);
        for(String role:List.of(APP,READER)){
            owner.execute("GRANT USAGE ON SCHEMA app TO "+role);
            owner.execute("GRANT SELECT ON app.mrr_w2_event, app.medical_audit_event TO "+role);
        }
        owner.execute("GRANT INSERT(operation_id,phase,observation) ON app.mrr_w2_event TO "+APP);
        owner.execute("GRANT INSERT ON app.medical_audit_event TO "+APP);
        owner.execute("GRANT SELECT ON app.mrr_test_audit_chain,app.mrr_test_audit_head TO "+READER);
        identity(app,APP);identity(reader,READER);
    }
    DataSource role(String name){
        String password=UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");
        owner.execute("CREATE ROLE "+name+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD '"+password+"'");
        var source=new DriverManagerDataSource(postgresqlJdbcUrl(),name,password);
        source.setDriverClassName("org.postgresql.Driver");
        return source;
    }
    void identity(JdbcTemplate db,String role){
        assertThat(db.queryForObject("SELECT session_user::text",String.class)).isEqualTo(role);
        assertThat(db.queryForObject("SELECT current_user::text",String.class)).isEqualTo(role);
        assertThat(db.queryForObject("SELECT NOT (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class)).isTrue();
        assertThat(db.queryForObject("SELECT current_setting('is_superuser')",String.class)).isEqualTo("off");
    }
    @AfterEach void cleanup(){
        if(!guarded)return;
        owner.execute("DROP TRIGGER IF EXISTS mrr_test_audit_chain_after_insert ON app.medical_audit_event");
        owner.update("DELETE FROM app.medical_audit_event");
        owner.execute("DROP TABLE IF EXISTS app.mrr_w3_gap, app.mrr_w3_key, app.mrr_w2_event, app.mrr_w2_claim, app.mrr_w2_command, app.mrr_test_audit_chain, app.mrr_test_audit_head");
        owner.execute("DROP FUNCTION IF EXISTS app.mrr_test_audit_append()");
        if(appCreated){owner.execute("DROP OWNED BY "+APP);owner.execute("DROP ROLE "+APP);}
        if(readerCreated){owner.execute("DROP OWNED BY "+READER);owner.execute("DROP ROLE "+READER);}
    }
    String table(String ledger){return ledger.equals("w2")?"app.mrr_w2_event":"app.medical_audit_event";}
    String key(String ledger){return ledger.equals("w2")?"operation_id::text || ':' || phase":"event_id";}
    UUID seedCommand(){
        UUID id=UUID.randomUUID();
        owner.update("INSERT INTO app.mrr_w2_command(operation_id,actor_id,request_digest,state,reason,admitted_revision) VALUES (?,1,repeat('a',64),'REJECTED','SYNTHETIC',0)",id);
        return id;
    }
    int append(JdbcTemplate db,String ledger,UUID id,boolean outcome,boolean ignoreDuplicate){
        String suffix=ignoreDuplicate?" ON CONFLICT DO NOTHING":"";
        if(ledger.equals("w2"))return db.update("INSERT INTO app.mrr_w2_event(operation_id,phase,observation) VALUES (?,?,?)"+suffix,id,outcome?"OUTCOME":"INTENT",outcome?"REJECTED":"ADMITTED");
        return db.update("""
            INSERT INTO app.medical_audit_event(event_id,correlation_id,request_id,phase,actor_id,method,route,target,observed_at,observation,http_status)
            VALUES (?,?,?, ?,1,'GET','/synthetic','synthetic',TIMESTAMP '2026-12-11 00:00:00',?,?)
            """+suffix,id+(outcome?"-O":"-I"),id.toString(),id.toString(),outcome?"OUTCOME":"INTENT",outcome?"HTTP_COMPLETED":"ADMITTED",outcome?"403":null);
    }
    UUID pair(String ledger){
        UUID id=ledger.equals("w2")?seedCommand():UUID.randomUUID();
        assertThat(append(app,ledger,id,false,false)).isEqualTo(1);
        assertThat(append(app,ledger,id,true,false)).isEqualTo(1);
        return id;
    }
    long count(JdbcTemplate db,String table){return db.queryForObject("SELECT count(*) FROM "+table,Long.class);}
    Anchor head(JdbcTemplate db,String ledger){
        return db.queryForObject("SELECT seq,digest FROM app.mrr_test_audit_head WHERE ledger=?",(rs,n)->new Anchor(rs.getLong(1),rs.getString(2)),ledger);
    }
    TransactionTemplate transaction(DataSource source,boolean readOnly){
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setReadOnly(readOnly);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);tx.setTimeout(15);
        return tx;
    }
    static String sha(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException ex){throw new AssertionError(ex);}
    }
    // Use one read-only consistent snapshot, independent Java SHA-256. Never trust stored head alone.
    Verdict verify(String ledger,Anchor anchor){
        return transaction(readerDs,true).execute(status->{
            reader.execute("SET LOCAL TIME ZONE 'UTC'");reader.execute("SET LOCAL DateStyle='ISO, YMD'");
            String sql="""
                WITH payloads AS (SELECT %s AS event_key,to_jsonb(e) AS payload FROM %s e),
                chain AS (SELECT * FROM app.mrr_test_audit_chain WHERE ledger=?)
                SELECT c.seq,c.event_key,p.event_key,c.previous_digest,c.digest,
                       jsonb_build_array('mrr-audit-chain-v1',c.ledger,c.seq,c.previous_digest,p.payload)::text
                FROM chain c FULL JOIN payloads p USING(event_key) ORDER BY c.seq NULLS LAST
                """.formatted(key(ledger),table(ledger));
            var entries=reader.query(sql,(rs,n)->new Entry(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),ledger);
            long n=0;String prev=ZERO;
            boolean anchored=anchor==null||(anchor.seq()==0&&ZERO.equals(anchor.digest()));
            // Check event/chain coverage before ordered link checks: a missing chain
            // row sorts last in the FULL JOIN but must be classified as coverage loss.
            if(entries.stream().anyMatch(e->e.key()==null||e.actualKey()==null))
                return new Verdict(false,"COVERAGE");
            for(var e:entries){
                if(e.seq()!=++n||!prev.equals(e.previous()))return new Verdict(false,"LINK");
                if(!sha(e.canonical()).equals(e.digest()))return new Verdict(false,"DIGEST");
                prev=e.digest();
                if(anchor!=null&&n==anchor.seq())anchored=prev.equals(anchor.digest());
            }
            if(!head(reader,ledger).equals(new Anchor(n,prev)))return new Verdict(false,"HEAD");
            if(!anchored)return new Verdict(false,"ANCHOR");
            return new Verdict(true,"OK");
        });
    }
    void denied(JdbcTemplate db,String sql){
        assertThatThrownBy(()->db.execute(sql)).isInstanceOf(DataAccessException.class)
            .satisfies(ex->assertThat(((SQLException)((DataAccessException)ex).getRootCause()).getSQLState()).isEqualTo("42501"));
    }
    @Test void appendOnlyAclAndAtomicity(){
        String ownerRole=owner.queryForObject("SELECT current_user::text",String.class);
        assertThat(ownerRole).matches("[a-z_][a-z_0-9]*");
        int denied=0;
        for(String ledger:LEDGERS){
            UUID id=pair(ledger);
            Anchor pinned=head(reader,ledger);
            assertThat(pinned.seq()).isEqualTo(2);
            assertThat(verify(ledger,pinned).valid()).isTrue();
            for(String sql:List.of("UPDATE "+table(ledger)+" SET observation='ADMITTED'",
                "DELETE FROM "+table(ledger),"TRUNCATE "+table(ledger),
                "ALTER TABLE "+table(ledger)+" DISABLE TRIGGER mrr_test_audit_chain_after_insert",
                "ALTER TABLE "+table(ledger)+" ADD COLUMN unauthorized text")){
                denied(app,sql);denied++;
            }
            assertThat(append(app,ledger,id,false,true)).isZero();
            assertThat(append(app,ledger,id,true,true)).isZero();
            UUID rolled=ledger.equals("w2")?seedCommand():UUID.randomUUID();
            transaction(appDs,false).executeWithoutResult(t->{
                assertThat(append(app,ledger,rolled,false,false)).isEqualTo(1);
                t.setRollbackOnly();
            });
            assertThat(head(reader,ledger)).isEqualTo(pinned);
            assertThat(count(app,table(ledger))).isEqualTo(2);
            assertThat(verify(ledger,pinned).valid()).isTrue();
            denied(reader,"DELETE FROM "+table(ledger));denied++;
            // A read-only verifier cannot use the same INSERT path even for valid data.
            assertThatThrownBy(()->append(reader,ledger,rolled,false,false)).isInstanceOf(DataAccessException.class)
                .satisfies(ex->assertThat(((SQLException)((DataAccessException)ex).getRootCause()).getSQLState()).isEqualTo("42501"));
            denied++;
        }
        for(String sql:List.of(
            "INSERT INTO app.mrr_test_audit_chain VALUES ('w2',9,'forged',repeat('0',64),repeat('0',64))",
            "UPDATE app.mrr_test_audit_chain SET digest=repeat('0',64)",
            "DELETE FROM app.mrr_test_audit_chain","TRUNCATE app.mrr_test_audit_chain",
            "UPDATE app.mrr_test_audit_head SET seq=0","DELETE FROM app.mrr_test_audit_head",
            "ALTER TABLE app.mrr_test_audit_head ADD COLUMN unauthorized text",
            "CREATE TABLE app.mrr_test_unauthorized(id int)",
            "SET ROLE "+ownerRole)){
            denied(app,sql);denied++;
        }
        denied(reader,"UPDATE app.mrr_test_audit_head SET seq=0");denied++;
        assertThat(denied).isEqualTo(24);
        for(String ledger:LEDGERS)assertThat(verify(ledger,head(reader,ledger)).valid()).isTrue();
        System.out.printf("W3_AUDIT_ACL ledgers=2 actual_logins=2 appended=4 denied=%d duplicates_noop=4 rollback_noop=2 paired=2%n",denied);
    }
    @Test void concurrentAppendMaintainsChain() throws Exception{
        Map<String,List<UUID>> inputs=new HashMap<>();
        for(String ledger:LEDGERS){
            List<UUID> ids=new ArrayList<>();
            for(int i=0;i<40;i++)ids.add(ledger.equals("w2")?seedCommand():UUID.randomUUID());
            inputs.put(ledger,ids);
        }
        var pool=Executors.newFixedThreadPool(4);var start=new CountDownLatch(1);
        List<Future<?>> futures=new ArrayList<>();
        try{
            for(int worker=0;worker<4;worker++){
                final int offset=worker*10;
                futures.add(pool.submit(()->{
                    assertThat(start.await(5,TimeUnit.SECONDS)).isTrue();
                    for(int i=offset;i<offset+10;i++)for(String ledger:LEDGERS){
                        UUID id=inputs.get(ledger).get(i);
                        assertThat(append(app,ledger,id,false,false)).isEqualTo(1);
                        assertThat(append(app,ledger,id,true,false)).isEqualTo(1);
                    }
                    return null;
                }));
            }
            start.countDown();for(var f:futures)f.get(45,TimeUnit.SECONDS);
        }finally{start.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue();}
        for(String ledger:LEDGERS){
            Anchor anchor=head(reader,ledger);
            assertThat(anchor.seq()).isEqualTo(80);
            assertThat(count(app,table(ledger))).isEqualTo(80);
            assertThat(verify(ledger,anchor).valid()).isTrue();
            String id=ledger.equals("w2")?"operation_id":"correlation_id";
            assertThat(app.queryForObject("SELECT count(*) FROM (SELECT "+id+" FROM "+table(ledger)+" GROUP BY "+id+" HAVING count(*)=2 AND count(*) FILTER(WHERE phase='INTENT')=1 AND count(*) FILTER(WHERE phase='OUTCOME')=1) p",Long.class)).isEqualTo(40);
        }
        System.out.println("W3_AUDIT_CONCURRENT workers=4 ledgers=2 append=160 paired=80 verified=160");
    }

    static AuditAnchorFileStore.Point point(Anchor a){return new AuditAnchorFileStore.Point(a.seq(),a.digest());}
    static Anchor anchor(AuditAnchorFileStore.Point p){return new Anchor(p.seq(),p.digest());}
    // Capture head and validate every anchored prefix within one repeatable-read snapshot.
    AuditAnchorFileStore.Point verifiedCheckpoint(AuditAnchorFileStore store,String ledger)throws java.io.IOException{
        var trusted=store.history(ledger);
        return transaction(readerDs,true).execute(t->{
            for(var p:trusted)if(!verify(ledger,anchor(p)).valid())throw new IllegalStateException("anchor mismatch");
            var candidate=head(reader,ledger);
            if(!verify(ledger,candidate).valid())throw new IllegalStateException("invalid candidate");
            return point(candidate);
        });
    }
    boolean checkpoint(AuditAnchorFileStore store,String ledger)throws java.io.IOException{
        var expected=store.latest(ledger);
        var next=verifiedCheckpoint(store,ledger);
        return store.append(ledger,expected,next,"none");
    }
    int anchorWorker(AuditAnchorFileStore store,String ledger,AuditAnchorFileStore.Point expected,
        AuditAnchorFileStore.Point next,String fault,java.nio.file.Path log)throws Exception{
        var process=new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xmx64m","-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
            AuditAnchorFileStore.class.getName(),store.root.toString(),ledger,Long.toString(expected.seq()),expected.digest(),
            Long.toString(next.seq()),next.digest(),fault).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try{
            assertThat(process.waitFor(15,TimeUnit.SECONDS)).isTrue();
            return process.exitValue();
        }finally{
            if(process.isAlive()){process.destroyForcibly();assertThat(process.waitFor(10,TimeUnit.SECONDS)).isTrue();}
        }
    }
    void coherentRewrite(String ledger,long sequence){
        editPayload(ledger,eventKeyAt(ledger,sequence));
        transaction(ds,false).executeWithoutResult(t->{
            owner.execute("SET LOCAL TIME ZONE 'UTC'");owner.execute("SET LOCAL DateStyle='ISO, YMD'");
            String sql="""
                UPDATE app.mrr_test_audit_chain c SET digest=encode(sha256(convert_to(
                jsonb_build_array('mrr-audit-chain-v1',c.ledger,c.seq,c.previous_digest,to_jsonb(e))::text,'UTF8')),'hex')
                FROM %s e WHERE c.ledger=? AND c.seq=? AND c.event_key=(%s)
                """.formatted(table(ledger),key(ledger));
            assertThat(owner.update(sql,ledger,sequence)).isEqualTo(1);
            assertThat(owner.update("UPDATE app.mrr_test_audit_head h SET digest=c.digest FROM app.mrr_test_audit_chain c WHERE h.ledger=? AND c.ledger=h.ledger AND c.seq=?",ledger,sequence)).isEqualTo(1);
        });
    }
    @Test void durableIndependentAnchorsDetectCoordinatedMutation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var store=new AuditAnchorFileStore(root.resolve("independent"));
        store.initialize();
        for(String ledger:LEDGERS){
            pair(ledger);pair(ledger);assertThat(checkpoint(store,ledger)).isTrue();
            pair(ledger);assertThat(checkpoint(store,ledger)).isTrue();
            assertThat(store.history(ledger).stream().map(AuditAnchorFileStore.Point::seq).toList()).containsExactly(0L,4L,6L);
        }
        var reopened=new AuditAnchorFileStore(store.root);
        // Separate DB-owner transactions coordinate payload, chain and head. DB-only validation still passes.
        coherentRewrite("w2",6);
        String tail=eventKeyAt("medical",6);
        transaction(ds,false).executeWithoutResult(t->{
            assertThat(owner.update("DELETE FROM "+table("medical")+" WHERE "+key("medical")+"=?",tail)).isEqualTo(1);
            assertThat(owner.update("DELETE FROM app.mrr_test_audit_chain WHERE ledger='medical' AND seq=6")).isEqualTo(1);
            assertThat(owner.update("UPDATE app.mrr_test_audit_head h SET seq=5,digest=c.digest FROM app.mrr_test_audit_chain c WHERE h.ledger='medical' AND c.ledger=h.ledger AND c.seq=5")).isEqualTo(1);
        });
        for(String ledger:LEDGERS){
            assertThat(verify(ledger,null)).isEqualTo(new Verdict(true,"OK"));
            var trusted=reopened.latest(ledger);
            assertThat(verify(ledger,anchor(trusted))).isEqualTo(new Verdict(false,"ANCHOR"));
            assertThatThrownBy(()->checkpoint(reopened,ledger)).isInstanceOf(IllegalStateException.class);
            assertThat(reopened.latest(ledger)).isEqualTo(trusted);
            assertThat(reopened.history(ledger)).hasSize(3);
            assertThatThrownBy(()->reopened.append(ledger,AuditAnchorFileStore.ZERO,new AuditAnchorFileStore.Point(7,BAD),"none"))
                .isInstanceOf(java.io.IOException.class);
            assertThatThrownBy(()->reopened.append(ledger,trusted,new AuditAnchorFileStore.Point(trusted.seq(),BAD),"none"))
                .isInstanceOf(java.io.IOException.class);
        }
        // A corrupt persisted checkpoint must never be treated as an empty or fresh store.
        var file=reopened.directory("w2").resolve(AuditAnchorFileStore.fileName(4));
        java.nio.file.Files.writeString(file,"corrupt",java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
        assertThatThrownBy(()->checkpoint(reopened,"w2")).isInstanceOf(java.io.IOException.class);
        assertThat(reopened.history("medical")).hasSize(3);
        java.nio.file.Files.delete(reopened.directory("medical").resolve(AuditAnchorFileStore.fileName(0)));
        assertThatThrownBy(()->checkpoint(reopened,"medical")).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(()->reopened.initialize()).isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
        System.out.println("W3_ANCHOR_TAMPER ledgers=2 checkpoints=4 genesis=2 coherent_rewrite=1 coherent_truncate=1 db_only_false_accept=2 external_reject=2 refused_reanchor=2 stale_cas=2 same_seq_conflict=2 corrupt_store_reject=1 missing_genesis_reject=1 reinitialize_reject=1");
    }
    @Test void anchorWorkerCrashAndReconciliation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var store=new AuditAnchorFileStore(root.resolve("independent"));store.initialize();
        for(String ledger:LEDGERS){
            pair(ledger);assertThat(checkpoint(store,ledger)).isTrue();
            var prior=store.latest(ledger);
            pair(ledger);
            // A rolled back event must not be counted in the pending committed suffix.
            UUID rolled=ledger.equals("w2")?seedCommand():UUID.randomUUID();
            transaction(appDs,false).executeWithoutResult(t->{append(app,ledger,rolled,false,false);t.setRollbackOnly();});
            var pending=verifiedCheckpoint(store,ledger);
            assertThat(pending.seq()).isEqualTo(4L);
            assertThat(anchorWorker(store,ledger,prior,pending,"before",root.resolve(ledger+"-before.log"))).isEqualTo(71);
            var recovered=new AuditAnchorFileStore(store.root);
            assertThat(recovered.latest(ledger)).isEqualTo(prior);
            assertThat(head(reader,ledger).seq()-recovered.latest(ledger).seq()).isEqualTo(2L);
            assertThat(checkpoint(recovered,ledger)).isTrue();
            assertThat(recovered.latest(ledger)).isEqualTo(pending);
            assertThat(checkpoint(recovered,ledger)).isFalse();
            pair(ledger);
            var next=verifiedCheckpoint(recovered,ledger);
            assertThat(next.seq()).isEqualTo(6L);
            assertThat(anchorWorker(recovered,ledger,pending,next,"after",root.resolve(ledger+"-after.log"))).isEqualTo(72);
            var again=new AuditAnchorFileStore(store.root);
            assertThat(again.latest(ledger)).isEqualTo(next);
            assertThat(again.append(ledger,pending,next,"none")).isFalse();
            assertThat(checkpoint(again,ledger)).isFalse();
            assertThat(head(reader,ledger).seq()-again.latest(ledger).seq()).isZero();
            assertThat(again.history(ledger).stream().map(AuditAnchorFileStore.Point::seq).toList()).containsExactly(0L,2L,4L,6L);
            assertThat(count(reader,table(ledger))).isEqualTo(6L);
            assertThat(verify(ledger,anchor(next))).isEqualTo(new Verdict(true,"OK"));
            try(var files=java.nio.file.Files.list(again.directory(ledger))){
                assertThat(files.filter(p->p.getFileName().toString().endsWith(".tmp")).count()).isEqualTo(2L);
            }
        }
        System.out.println("W3_ANCHOR_CRASH ledgers=2 child_jvm=4 before_publish_crash=2 after_publish_crash=2 committed_events=12 rollback_events=2 missing_events_reconciled=4 checkpoint_backfill=2 persisted_ack_loss=2 replay_noop=6 pending_events=0 checkpoints=6 genesis=2 staging_left=4");
    }
    // The independently retained witness must be an exact prefix of remote history.
    // Never accept a remote response as a new trust root after loss of connectivity.
    boolean syncRemote(AuditRemoteAnchorMock remote,AuditAnchorFileStore witness,String ledger)throws Exception{
        var local=witness.history(ledger);
        var distant=remote.history(ledger);
        if(distant.size()<local.size()||!distant.subList(0,local.size()).equals(local))
            throw new IllegalStateException("remote anchor rollback or fork");
        var candidate=transaction(readerDs,true).execute(t->{
            for(var p:distant)if(!verify(ledger,anchor(p)).valid())throw new IllegalStateException("remote prefix mismatch");
            var h=head(reader,ledger);
            if(!verify(ledger,h).valid())throw new IllegalStateException("invalid candidate");
            return point(h);
        });
        // Catch up witness only from validated remote records.
        for(int i=local.size();i<distant.size();i++)
            witness.append(ledger,distant.get(i-1),distant.get(i),"none");
        var expected=distant.getLast();
        if(expected.equals(candidate))return false;
        if(remote.append(ledger,expected,candidate)!=201)throw new java.io.IOException("remote append not confirmed");
        var confirmed=remote.history(ledger);
        var required=new ArrayList<>(distant);required.add(candidate);
        if(!confirmed.equals(required))throw new IllegalStateException("remote confirmation mismatch");
        witness.append(ledger,expected,candidate,"none");
        return true;
    }
    @Test void remoteAnchorPermissionsRollbackAndFork(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var witness=new AuditAnchorFileStore(root.resolve("witness"));witness.initialize();
        try(var remote=new AuditRemoteAnchorMock(root.resolve("remote"))){
            for(String ledger:LEDGERS){
                pair(ledger);assertThat(syncRemote(remote,witness,ledger)).isTrue();
                pair(ledger);assertThat(syncRemote(remote,witness,ledger)).isTrue();
                var before=remote.history(ledger);
                var trusted=witness.latest(ledger);
                assertThat(before).isEqualTo(witness.history(ledger));
                String payload=AuditRemoteAnchorMock.body(trusted,new AuditAnchorFileStore.Point(6,BAD));
                assertThat(remote.request("GET",ledger,null,"").statusCode()).isEqualTo(403);
                assertThat(remote.request("GET",ledger,remote.writeToken,"").statusCode()).isEqualTo(403);
                assertThat(remote.request("POST",ledger,remote.readToken,payload).statusCode()).isEqualTo(403);
                assertThat(remote.request("POST",ledger,UUID.randomUUID().toString(),payload).statusCode()).isEqualTo(403);
                assertThat(remote.request("DELETE",ledger,remote.writeToken,"").statusCode()).isEqualTo(403);
                assertThat(remote.request("PUT",ledger,remote.writeToken,payload).statusCode()).isEqualTo(403);
                assertThat(remote.append(ledger,AuditAnchorFileStore.ZERO,new AuditAnchorFileStore.Point(6,BAD))).isEqualTo(409);
                assertThat(remote.append(ledger,trusted,new AuditAnchorFileStore.Point(4,BAD))).isEqualTo(409);
                assertThat(remote.history(ledger)).isEqualTo(before);
                // Fault injection only: administrator rolls back the remote files; its own history remains valid.
                var tail=remote.store.directory(ledger).resolve(AuditAnchorFileStore.fileName(4));
                var backup=root.resolve(ledger+"-saved.anchor");
                java.nio.file.Files.move(tail,backup);
                try{
                    assertThat(remote.history(ledger)).isEqualTo(before.subList(0,2));
                    var reopened=new AuditAnchorFileStore(witness.root);
                    assertThatThrownBy(()->syncRemote(remote,reopened,ledger)).isInstanceOf(IllegalStateException.class)
                        .hasMessage("remote anchor rollback or fork");
                    assertThat(reopened.latest(ledger)).isEqualTo(trusted);
                    // Coherent remote fork at the same sequence with a valid local record checksum.
                    assertThat(remote.store.append(ledger,before.get(1),new AuditAnchorFileStore.Point(4,BAD),"none")).isTrue();
                    assertThat(remote.history(ledger).getLast()).isEqualTo(new AuditAnchorFileStore.Point(4,BAD));
                    assertThatThrownBy(()->syncRemote(remote,reopened,ledger)).isInstanceOf(IllegalStateException.class)
                        .hasMessage("remote anchor rollback or fork");
                    assertThat(reopened.history(ledger)).isEqualTo(before);
                }finally{
                    java.nio.file.Files.deleteIfExists(tail);java.nio.file.Files.move(backup,tail);
                }
                assertThat(remote.history(ledger)).isEqualTo(before);
                assertThat(syncRemote(remote,witness,ledger)).isFalse();
                assertThat(verify(ledger,anchor(trusted))).isEqualTo(new Verdict(true,"OK"));
                // Even an authorized append-only writer cannot establish a false database prefix in the witness.
                pair(ledger);
                assertThat(remote.append(ledger,trusted,new AuditAnchorFileStore.Point(6,BAD))).isEqualTo(201);
                assertThatThrownBy(()->syncRemote(remote,witness,ledger)).isInstanceOf(IllegalStateException.class)
                    .hasMessage("remote prefix mismatch");
                assertThat(witness.history(ledger)).isEqualTo(before);
                java.nio.file.Files.delete(remote.store.directory(ledger).resolve(AuditAnchorFileStore.fileName(6)));
                // Coordinated rollback of both the database and remote store to sequence 2.
                java.nio.file.Files.delete(tail);
                transaction(ds,false).executeWithoutResult(t->{
                    var keys=owner.queryForList("SELECT event_key FROM app.mrr_test_audit_chain WHERE ledger=? AND seq>2",String.class,ledger);
                    assertThat(keys).hasSize(4);
                    for(String k:keys)assertThat(owner.update("DELETE FROM "+table(ledger)+" WHERE "+key(ledger)+"=?",k)).isEqualTo(1);
                    assertThat(owner.update("DELETE FROM app.mrr_test_audit_chain WHERE ledger=? AND seq>2",ledger)).isEqualTo(4);
                    assertThat(owner.update("UPDATE app.mrr_test_audit_head h SET seq=2,digest=c.digest FROM app.mrr_test_audit_chain c WHERE h.ledger=? AND c.ledger=h.ledger AND c.seq=2",ledger)).isEqualTo(1);
                });
                assertThat(verify(ledger,anchor(remote.history(ledger).getLast()))).isEqualTo(new Verdict(true,"OK"));
                assertThatThrownBy(()->syncRemote(remote,new AuditAnchorFileStore(witness.root),ledger))
                    .isInstanceOf(IllegalStateException.class).hasMessage("remote anchor rollback or fork");
                assertThat(witness.history(ledger)).isEqualTo(before);
            }
        }
        System.out.println("W3_REMOTE_ANCHOR ledgers=2 permission_denied=12 cas_conflict=4 remote_rollback=2 remote_fork=2 witness_unchanged=4 restored=2 replay_noop=2 false_extension_reject=2 coordinated_rollback_reject=2");
    }
    @Test void remoteAnchorNetworkLossAndCatchup(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var witness=new AuditAnchorFileStore(root.resolve("witness"));witness.initialize();
        try(var remote=new AuditRemoteAnchorMock(root.resolve("remote"))){
            for(String ledger:LEDGERS){pair(ledger);assertThat(syncRemote(remote,witness,ledger)).isTrue();}
            remote.stop(); // Actual loopback listener closed; no injected client-side exception.
            for(String ledger:LEDGERS){
                pair(ledger);pair(ledger);
                UUID rolled=ledger.equals("w2")?seedCommand():UUID.randomUUID();
                transaction(appDs,false).executeWithoutResult(t->{append(app,ledger,rolled,false,false);t.setRollbackOnly();});
                assertThatThrownBy(()->syncRemote(remote,witness,ledger)).isInstanceOf(java.io.IOException.class);
                assertThat(witness.latest(ledger).seq()).isEqualTo(2L);
                assertThat(head(reader,ledger).seq()-witness.latest(ledger).seq()).isEqualTo(4L);
            }
            remote.start();
            var reopened=new AuditAnchorFileStore(witness.root);
            for(String ledger:LEDGERS){
                assertThat(remote.history(ledger).getLast().seq()).isEqualTo(2L);
                assertThat(syncRemote(remote,reopened,ledger)).isTrue();
                assertThat(reopened.latest(ledger).seq()).isEqualTo(6L);
                assertThat(syncRemote(remote,reopened,ledger)).isFalse();
                pair(ledger);
                remote.dropAck.set(true);
                assertThatThrownBy(()->syncRemote(remote,reopened,ledger)).isInstanceOf(java.io.IOException.class);
                assertThat(reopened.latest(ledger).seq()).isEqualTo(6L);
                assertThat(remote.history(ledger).getLast().seq()).isEqualTo(8L);
                assertThat(syncRemote(remote,new AuditAnchorFileStore(witness.root),ledger)).isFalse();
                assertThat(reopened.latest(ledger).seq()).isEqualTo(8L);
                assertThat(remote.history(ledger)).isEqualTo(reopened.history(ledger));
                assertThat(reopened.history(ledger).stream().map(AuditAnchorFileStore.Point::seq).toList()).containsExactly(0L,2L,6L,8L);
                assertThat(head(reader,ledger).seq()-reopened.latest(ledger).seq()).isZero();
                assertThat(count(reader,table(ledger))).isEqualTo(8L);
                assertThat(verify(ledger,anchor(reopened.latest(ledger)))).isEqualTo(new Verdict(true,"OK"));
            }
        }
        System.out.println("W3_REMOTE_RECOVERY ledgers=2 offline_reject=2 unanchored_catchup=8 checkpoint_backfill=2 ack_disconnect=2 ack_reconciled_events=4 replay_noop=2 committed_events=16 rollback_events=2 pending_events=0");
    }
    @Test void signedWormAnchorsAndKeyRotation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var k1=AuditSignedAnchorMock.keys();var k2=AuditSignedAnchorMock.keys();
        var authority=AuditSignedAnchorMock.keys();var rogue=AuditSignedAnchorMock.keys();
        var store=new AuditSignedAnchorMock(root.resolve("signed"),k1.getPublic(),authority.getPublic());
        store.initialize();
        for(String ledger:LEDGERS){
            String other=ledger.equals("w2")?"medical":"w2";
            pair(ledger);
            var first=point(head(reader,ledger));
            var one=AuditSignedAnchorMock.signed(ledger,"k1",AuditAnchorFileStore.ZERO,first,k1.getPrivate());
            assertThat(store.append(ledger,one)).isTrue();
            assertThat(store.append(ledger,one)).isFalse();
            pair(ledger);
            var second=point(head(reader,ledger));
            var early=AuditSignedAnchorMock.signed(ledger,"k2",first,second,k2.getPrivate());
            assertThatThrownBy(()->store.append(ledger,early)).isInstanceOf(java.io.IOException.class);
            var forged=AuditSignedAnchorMock.signed(ledger,"k1",first,second,rogue.getPrivate());
            assertThatThrownBy(()->store.append(ledger,forged)).isInstanceOf(java.io.IOException.class);
            var valid=AuditSignedAnchorMock.signed(ledger,"k1",first,second,k1.getPrivate());
            var unknown=AuditSignedAnchorMock.signed(ledger,"unknown",first,second,k1.getPrivate());
            assertThatThrownBy(()->store.append(ledger,unknown)).isInstanceOf(java.io.IOException.class);
            byte[] damaged=Base64.getDecoder().decode(valid.signature());damaged[0]^=1;
            var damagedSignature=new AuditSignedAnchorMock.Signed(ledger,"k1",first,second,Base64.getEncoder().encodeToString(damaged));
            assertThatThrownBy(()->store.append(ledger,damagedSignature)).isInstanceOf(java.io.IOException.class);
            var altered=new AuditSignedAnchorMock.Signed(ledger,"k1",first,new AuditAnchorFileStore.Point(4,BAD),valid.signature());
            assertThatThrownBy(()->store.append(ledger,altered)).isInstanceOf(java.io.IOException.class);
            var wrongLedger=new AuditSignedAnchorMock.Signed(other,"k1",first,second,valid.signature());
            assertThatThrownBy(()->store.append(ledger,wrongLedger)).isInstanceOf(java.io.IOException.class);
            var wrongPrevious=new AuditSignedAnchorMock.Signed(ledger,"k1",new AuditAnchorFileStore.Point(2,BAD),second,valid.signature());
            assertThatThrownBy(()->store.append(ledger,wrongPrevious)).isInstanceOf(java.io.IOException.class);
            var wrongSequence=new AuditSignedAnchorMock.Signed(ledger,"k1",first,new AuditAnchorFileStore.Point(5,second.digest()),valid.signature());
            assertThatThrownBy(()->store.append(ledger,wrongSequence)).isInstanceOf(java.io.IOException.class);
            assertThat(store.history(ledger)).containsExactly(one);
            var unauthorized=AuditSignedAnchorMock.rotation(ledger,first,k2.getPublic(),k1.getPrivate());
            assertThatThrownBy(()->store.rotate(ledger,unauthorized)).isInstanceOf(java.io.IOException.class);
            var wrongBoundary=AuditSignedAnchorMock.rotation(ledger,second,k2.getPublic(),authority.getPrivate());
            assertThatThrownBy(()->store.rotate(ledger,wrongBoundary)).isInstanceOf(java.io.IOException.class);
            var rotation=AuditSignedAnchorMock.rotation(ledger,first,k2.getPublic(),authority.getPrivate());
            assertThat(store.rotate(ledger,rotation)).isTrue();
            assertThat(store.rotate(ledger,rotation)).isFalse();
            var conflictingRotation=AuditSignedAnchorMock.rotation(ledger,first,rogue.getPublic(),authority.getPrivate());
            assertThatThrownBy(()->store.rotate(ledger,conflictingRotation)).isInstanceOf(java.io.IOException.class);
            assertThatThrownBy(()->AuditSignedAnchorMock.writeOnce(store.rotationPath(ledger),conflictingRotation.encoded()))
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
            assertThatThrownBy(()->store.append(ledger,valid)).isInstanceOf(java.io.IOException.class);
            assertThat(store.append(ledger,early)).isTrue();
            assertThat(store.append(ledger,early)).isFalse();
            var conflict=AuditSignedAnchorMock.signed(ledger,"k2",first,new AuditAnchorFileStore.Point(4,BAD),k2.getPrivate());
            assertThatThrownBy(()->store.append(ledger,conflict)).isInstanceOf(java.io.IOException.class);
            assertThatThrownBy(()->AuditSignedAnchorMock.writeOnce(store.checkpointPath(ledger,4),conflict.encoded()))
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
            pair(ledger);
            var third=point(head(reader,ledger));
            var three=AuditSignedAnchorMock.signed(ledger,"k2",second,third,k2.getPrivate());
            assertThat(store.append(ledger,three)).isTrue();
            // Fresh reader uses only independently pinned public keys, no signer private key.
            var reopened=new AuditSignedAnchorMock(store.root,k1.getPublic(),authority.getPublic());
            assertThat(reopened.history(ledger)).containsExactly(one,early,three);
            for(var record:reopened.history(ledger))assertThat(verify(ledger,anchor(record.point()))).isEqualTo(new Verdict(true,"OK"));
            // Privileged filesystem modification is possible in a Mock; detect it rather than claim physical WORM.
            var path=store.checkpointPath(ledger,4);
            java.nio.file.Files.writeString(path,new AuditSignedAnchorMock.Signed(ledger,"k2",first,
                new AuditAnchorFileStore.Point(4,BAD),early.signature()).encoded(),java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
            try{assertThatThrownBy(()->reopened.history(ledger)).isInstanceOf(java.io.IOException.class);}
            finally{java.nio.file.Files.writeString(path,early.encoded(),java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);}
            var certPath=store.rotationPath(ledger);
            java.nio.file.Files.writeString(certPath,unauthorized.encoded(),java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
            try{assertThatThrownBy(()->reopened.history(ledger)).isInstanceOf(java.io.IOException.class);}
            finally{java.nio.file.Files.writeString(certPath,rotation.encoded(),java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);}
            var saved=root.resolve(ledger+"-rotation.saved");
            java.nio.file.Files.move(certPath,saved);
            try{assertThatThrownBy(()->reopened.history(ledger)).isInstanceOf(java.io.IOException.class);}
            finally{java.nio.file.Files.move(saved,certPath);}
            assertThat(reopened.history(ledger)).containsExactly(one,early,three);
            var wrongRoot=new AuditSignedAnchorMock(store.root,rogue.getPublic(),authority.getPublic());
            assertThatThrownBy(()->wrongRoot.history(ledger)).isInstanceOf(java.io.IOException.class);
            var wrongAuthority=new AuditSignedAnchorMock(store.root,k1.getPublic(),rogue.getPublic());
            assertThatThrownBy(()->wrongAuthority.history(ledger)).isInstanceOf(java.io.IOException.class);
            var savedMiddle=root.resolve(ledger+"-middle.saved");
            java.nio.file.Files.move(path,savedMiddle);
            try{assertThatThrownBy(()->reopened.history(ledger)).isInstanceOf(java.io.IOException.class);}
            finally{java.nio.file.Files.move(savedMiddle,path);}
            assertThat(reopened.history(ledger)).containsExactly(one,early,three);
            assertThat(head(reader,ledger).seq()).isEqualTo(6L);
        }
        System.out.println("W3_SIGNED_WORM ledgers=2 signed_anchors=6 historical_k1=2 active_k2=4 rotation=2 early_key_reject=2 rogue_signature_reject=2 payload_mutation_reject=8 unauthorized_rotation=2 boundary_reject=2 rotation_conflict=2 retired_key_reject=2 same_seq_reject=2 physical_create_conflict=4 replay_noop=6 file_tamper_detected=2 rotation_tamper_detected=2 missing_rotation_reject=2 unknown_key_reject=2 damaged_signature_reject=2 wrong_trust_root_reject=4 missing_middle_reject=2 verified=6 pending_events=0");
    }
    @Test void compromisedKeyRevocationAndNewTrustRoot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var leaked=AuditSignedAnchorMock.keys();
        var recoveryAuthority=AuditSignedAnchorMock.keys();
        var old=new AuditSignedAnchorMock(root.resolve("archive"),leaked.getPublic(),recoveryAuthority.getPublic());
        var witness=new AuditSignedAnchorMock(root.resolve("witness"),leaked.getPublic(),recoveryAuthority.getPublic());
        old.initialize();witness.initialize();
        var recovery=new AuditKeyRecoveryMock(old,witness,recoveryAuthority.getPublic());
        for(String ledger:LEDGERS){
            var fresh=AuditSignedAnchorMock.keys();
            pair(ledger);
            var first=point(head(reader,ledger));
            var historical=AuditSignedAnchorMock.signed(ledger,"k1",AuditAnchorFileStore.ZERO,first,leaked.getPrivate());
            assertThat(old.append(ledger,historical)).isTrue();
            assertThat(witness.append(ledger,historical)).isTrue();
            var staleRevocation=recovery.propose(ledger,recoveryAuthority.getPrivate());
            pair(ledger);
            var second=point(head(reader,ledger));
            var plausible=AuditSignedAnchorMock.signed(ledger,"k1",first,second,leaked.getPrivate());
            assertThat(old.append(ledger,plausible)).isTrue();
            pair(ledger);
            var reviewed=point(head(reader,ledger));
            // The simulated compromised signer produces a mathematically valid but false checkpoint.
            var forged=AuditSignedAnchorMock.signed(ledger,"k1",second,new AuditAnchorFileStore.Point(6,BAD),leaked.getPrivate());
            assertThat(old.append(ledger,forged)).isTrue();
            assertThat(old.history(ledger)).containsExactly(historical,plausible,forged);
            assertThat(verify(ledger,anchor(plausible.point()))).isEqualTo(new Verdict(true,"OK"));
            assertThat(verify(ledger,anchor(forged.point()))).isEqualTo(new Verdict(false,"ANCHOR"));
            assertThatThrownBy(()->recovery.revoke(ledger,staleRevocation)).isInstanceOf(java.io.IOException.class);
            var unauthorized=recovery.propose(ledger,leaked.getPrivate());
            assertThatThrownBy(()->recovery.revoke(ledger,unauthorized)).isInstanceOf(java.io.IOException.class);
            var revocation=recovery.propose(ledger,recoveryAuthority.getPrivate());
            assertThat(recovery.revoke(ledger,revocation)).isTrue();
            assertThat(recovery.revoke(ledger,revocation)).isFalse();
            var reopen=new AuditKeyRecoveryMock(new AuditSignedAnchorMock(old.root,leaked.getPublic(),recoveryAuthority.getPublic()),
                new AuditSignedAnchorMock(witness.root,leaked.getPublic(),recoveryAuthority.getPublic()),recoveryAuthority.getPublic());
            assertThat(reopen.readRevocation(ledger)).isEqualTo(revocation);
            var assessed=reopen.assess(ledger);
            assertThat(assessed.trusted()).containsExactly(historical);
            assertThat(assessed.quarantined()).containsExactly(plausible,forged);
            assertThatThrownBy(()->reopen.old.append(ledger,forged)).isInstanceOf(java.io.IOException.class).hasMessage("signing key revoked");
            var subsequent=AuditSignedAnchorMock.signed(ledger,"k1",forged.point(),new AuditAnchorFileStore.Point(8,BAD),leaked.getPrivate());
            assertThatThrownBy(()->reopen.old.append(ledger,subsequent)).isInstanceOf(java.io.IOException.class).hasMessage("signing key revoked");
            var ordinaryRotation=AuditSignedAnchorMock.rotation(ledger,forged.point(),fresh.getPublic(),recoveryAuthority.getPrivate());
            assertThatThrownBy(()->reopen.old.rotate(ledger,ordinaryRotation)).isInstanceOf(java.io.IOException.class).hasMessage("signing key revoked");
            assertThatThrownBy(()->reopen.history(ledger)).isInstanceOf(java.io.IOException.class);
            // Authority approval follows independent DB snapshot review; it does not rehabilitate the uncertain gap.
            var checked=transaction(readerDs,true).execute(t->{
                assertThat(verify(ledger,anchor(first))).isEqualTo(new Verdict(true,"OK"));
                var h=head(reader,ledger);
                assertThat(verify(ledger,h)).isEqualTo(new Verdict(true,"OK"));
                return point(h);
            });
            assertThat(checked).isEqualTo(reviewed);
            var falseApproval=reopen.approve(ledger,checked,fresh.getPublic(),leaked.getPrivate());
            assertThatThrownBy(()->reopen.establish(ledger,falseApproval)).isInstanceOf(java.io.IOException.class);
            var reuse=reopen.approve(ledger,checked,leaked.getPublic(),recoveryAuthority.getPrivate());
            assertThatThrownBy(()->reopen.establish(ledger,reuse)).isInstanceOf(java.io.IOException.class);
            var earlier=reopen.approve(ledger,AuditAnchorFileStore.ZERO,fresh.getPublic(),recoveryAuthority.getPrivate());
            assertThatThrownBy(()->reopen.establish(ledger,earlier)).isInstanceOf(java.io.IOException.class);
            var wrongBase=reopen.approve(ledger,new AuditAnchorFileStore.Point(first.seq(),BAD),fresh.getPublic(),recoveryAuthority.getPrivate());
            assertThatThrownBy(()->reopen.establish(ledger,wrongBase)).isInstanceOf(java.io.IOException.class);
            var approved=reopen.approve(ledger,checked,fresh.getPublic(),recoveryAuthority.getPrivate());
            assertThat(reopen.establish(ledger,approved)).isTrue();
            assertThat(reopen.establish(ledger,approved)).isFalse();
            assertThat(reopen.readRecovery(ledger).base()).isEqualTo(reviewed);
            assertThat(reopen.readRecovery(ledger).body()).endsWith("UNCERTAIN_GAP");
            assertThat(reopen.readRevocation(ledger).boundary()).isEqualTo(first);
            var wrongRoot=AuditSignedAnchorMock.keys();
            var conflicting=reopen.approve(ledger,checked,wrongRoot.getPublic(),recoveryAuthority.getPrivate());
            assertThatThrownBy(()->reopen.establish(ledger,conflicting)).isInstanceOf(java.io.IOException.class);
            pair(ledger);
            var latest=point(head(reader,ledger));String newId="recovery:"+AuditKeyRecoveryMock.keyId(fresh.getPublic());
            var impersonation=AuditSignedAnchorMock.signed(ledger,newId,checked,latest,leaked.getPrivate());
            assertThatThrownBy(()->reopen.append(ledger,impersonation)).isInstanceOf(java.io.IOException.class);
            var oldLabel=AuditSignedAnchorMock.signed(ledger,"k1",checked,latest,leaked.getPrivate());
            assertThatThrownBy(()->reopen.append(ledger,oldLabel)).isInstanceOf(java.io.IOException.class);
            var newAnchor=AuditSignedAnchorMock.signed(ledger,newId,checked,latest,fresh.getPrivate());
            assertThat(reopen.append(ledger,newAnchor)).isTrue();
            assertThat(reopen.append(ledger,newAnchor)).isFalse();
            var restarted=new AuditKeyRecoveryMock(reopen.old,reopen.witness,recoveryAuthority.getPublic());
            assertThat(restarted.history(ledger)).containsExactly(newAnchor);
            assertThat(verify(ledger,anchor(latest))).isEqualTo(new Verdict(true,"OK"));
            assertThat(restarted.assess(ledger)).isEqualTo(assessed);
            assertThat(restarted.old.history(ledger)).containsExactly(historical,plausible,forged);
            // Retain quarantined originals; corruption/deletion invalidates the incident evidence.
            var suspect=restarted.old.checkpointPath(ledger,6);
            var saved=root.resolve(ledger+"-suspect.saved");
            java.nio.file.Files.move(suspect,saved);
            try{assertThatThrownBy(()->restarted.history(ledger)).isInstanceOf(java.io.IOException.class);}
            finally{java.nio.file.Files.move(saved,suspect);}
            var revPath=restarted.revPath(ledger);var revSaved=root.resolve(ledger+"-rev.saved");
            java.nio.file.Files.move(revPath,revSaved);
            try{
                assertThatThrownBy(()->restarted.history(ledger)).isInstanceOf(java.io.IOException.class);
                assertThatThrownBy(()->restarted.old.append(ledger,subsequent)).isInstanceOf(java.io.IOException.class)
                    .hasMessage("signing key revoked");
            }finally{java.nio.file.Files.move(revSaved,revPath);}
            var cert=restarted.recoveryPath(ledger);
            java.nio.file.Files.writeString(cert,falseApproval.encoded(),java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
            try{assertThatThrownBy(()->restarted.history(ledger)).isInstanceOf(java.io.IOException.class);}
            finally{java.nio.file.Files.writeString(cert,approved.encoded(),java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);}
            assertThat(restarted.history(ledger)).containsExactly(newAnchor);
            assertThat(restarted.assess(ledger)).isEqualTo(assessed);
            assertThat(head(reader,ledger).seq()).isEqualTo(8L);
        }
        System.out.println("W3_KEY_RECOVERY ledgers=2 revocations=2 historical_trusted=2 quarantine=4 plausible_quarantine=2 forged_quarantine=2 stale_revocation_reject=2 unauthorized_revocation=2 old_epoch_reject=6 frozen_recovery_reject=2 unauthorized_recovery=2 old_key_reuse_reject=2 backward_base_reject=2 new_roots=2 conflict_recovery_reject=2 impersonation_reject=4 uncertain_gap_events=8 new_anchors=2 replay_noop=6 evidence_loss_reject=2 missing_revocation_reject=2 legacy_fallback_reject=2 bad_base_digest_reject=2 recovery_certificate_tamper_reject=2 preserved_old_anchors=6 committed_events=16");
    }
    @Test void crossNodeRevocationPropagationAndPartitionFence(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var leaked=AuditSignedAnchorMock.keys();
        var approval=AuditSignedAnchorMock.keys();
        var old=new AuditSignedAnchorMock(root.resolve("archive"),leaked.getPublic(),approval.getPublic());
        var witness=new AuditSignedAnchorMock(root.resolve("witness"),leaked.getPublic(),approval.getPublic());
        old.initialize();witness.initialize();
        var store=new AuditKeyRecoveryMock(old,witness,approval.getPublic());
        AuditRevocationPropagationMock.Snapshot foreign=null;
        for(String ledger:LEDGERS){
            var gate=new AuditRevocationPropagationMock.Authority(ledger,store,approval);
            var a=new AuditRevocationPropagationMock.Node(ledger,gate,approval.getPublic());
            var b=new AuditRevocationPropagationMock.Node(ledger,gate,approval.getPublic());
            var c=new AuditRevocationPropagationMock.Node(ledger,gate,approval.getPublic());
            pair(ledger);var first=point(head(reader,ledger));
            var historic=AuditSignedAnchorMock.signed(ledger,"k1",AuditAnchorFileStore.ZERO,first,leaked.getPrivate());
            assertThatThrownBy(()->a.append(historic)).isInstanceOf(java.io.IOException.class).hasMessage("sync required");
            a.sync();b.sync();c.sync();
            var initial=gate.snapshot();
            assertThat(a.append(historic)).isTrue();
            assertThat(b.append(historic)).isFalse();
            assertThat(witness.append(ledger,historic)).isTrue();
            pair(ledger);var reviewed=point(head(reader,ledger));
            var oldValue=AuditSignedAnchorMock.signed(ledger,"k1",first,reviewed,leaked.getPrivate());
            c.disconnect();
            assertThatThrownBy(()->c.append(oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("node isolated");
            assertThatThrownBy(()->c.accept(initial)).isInstanceOf(java.io.IOException.class).hasMessage("node isolated");
            var cert=store.propose(ledger,approval.getPrivate());
            var fakeRevocation=store.propose(ledger,leaked.getPrivate());
            assertThatThrownBy(()->gate.revoke(fakeRevocation)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            assertThat(gate.snapshot()).isEqualTo(initial);
            gate.revoke(cert);
            assertThatThrownBy(()->new AuditRevocationPropagationMock.Authority(ledger,store,approval))
                .isInstanceOf(java.io.IOException.class).hasMessage("authority recovery required");
            var frozen=gate.snapshot();
            assertThat(frozen.epoch()).isEqualTo(2);
            // Both connected nodes retain epoch 1 until explicit propagation.
            var pool=Executors.newFixedThreadPool(2);
            try{
                var f1=pool.submit(()->{assertThatThrownBy(()->a.append(oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("stale or foreign epoch");});
                var f2=pool.submit(()->{assertThatThrownBy(()->b.append(oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("stale or foreign epoch");});
                f1.get(5,TimeUnit.SECONDS);f2.get(5,TimeUnit.SECONDS);
            }finally{pool.shutdownNow();}
            assertThatThrownBy(()->c.append(oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("node isolated");
            a.sync();b.sync();
            assertThatThrownBy(()->a.append(oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("revoked epoch frozen");
            assertThatThrownBy(()->b.accept(initial)).isInstanceOf(java.io.IOException.class).hasMessage("stale or foreign epoch");
            assertThatThrownBy(()->b.append(oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("revoked epoch frozen");
            var fresh=AuditSignedAnchorMock.keys();
            assertThat(verify(ledger,anchor(reviewed))).isEqualTo(new Verdict(true,"OK"));
            var recovery=store.approve(ledger,reviewed,fresh.getPublic(),approval.getPrivate());
            var fakeRecovery=store.approve(ledger,reviewed,fresh.getPublic(),leaked.getPrivate());
            assertThatThrownBy(()->gate.recover(fakeRecovery)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            assertThat(gate.snapshot()).isEqualTo(frozen);
            gate.recover(recovery);
            assertThatThrownBy(()->new AuditRevocationPropagationMock.Authority(ledger,store,approval))
                .isInstanceOf(java.io.IOException.class).hasMessage("authority recovery required");
            var active=gate.snapshot();
            assertThat(active.epoch()).isEqualTo(3);
            pair(ledger);var latest=point(head(reader,ledger));
            var newId="recovery:"+AuditKeyRecoveryMock.keyId(fresh.getPublic());
            var newValue=AuditSignedAnchorMock.signed(ledger,newId,reviewed,latest,fresh.getPrivate());
            var impersonation=AuditSignedAnchorMock.signed(ledger,newId,reviewed,latest,leaked.getPrivate());
            assertThatThrownBy(()->a.append(newValue)).isInstanceOf(java.io.IOException.class).hasMessage("stale or foreign epoch");
            assertThatThrownBy(()->c.append(newValue)).isInstanceOf(java.io.IOException.class).hasMessage("node isolated");
            a.sync();
            assertThatThrownBy(()->a.append(impersonation)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            assertThatThrownBy(()->a.accept(frozen)).isInstanceOf(java.io.IOException.class).hasMessage("stale or foreign epoch");
            assertThat(a.append(newValue)).isTrue();
            c.reconnect();
            assertThatThrownBy(()->c.append(newValue)).isInstanceOf(java.io.IOException.class).hasMessage("sync required");
            assertThatThrownBy(()->c.accept(initial)).isInstanceOf(java.io.IOException.class).hasMessage("stale or foreign epoch");
            var fake=new AuditRevocationPropagationMock.Snapshot(ledger,active.epoch(),active.binding(),initial.signature());
            assertThatThrownBy(()->c.accept(fake)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            if(foreign!=null){
                var other=foreign;
                assertThatThrownBy(()->c.accept(other)).isInstanceOf(java.io.IOException.class).hasMessage("foreign ledger");
            }
            foreign=active;
            c.sync();b.sync();
            assertThat(c.append(newValue)).isFalse();
            assertThat(b.append(newValue)).isFalse();
            var restarted=new AuditRevocationPropagationMock.Node(ledger,gate,approval.getPublic());
            assertThatThrownBy(()->restarted.append(newValue)).isInstanceOf(java.io.IOException.class).hasMessage("sync required");
            restarted.sync();
            assertThat(restarted.append(newValue)).isFalse();
            assertThatThrownBy(()->restarted.append(impersonation)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            assertThat(old.history(ledger)).containsExactly(historic);
            assertThat(store.history(ledger)).containsExactly(newValue);
            assertThat(verify(ledger,anchor(latest))).isEqualTo(new Verdict(true,"OK"));
            assertThat(head(reader,ledger).seq()).isEqualTo(6L);
        }
        System.out.println("W3_NODE_REVOCATION ledgers=2 nodes=6 restarts=2 revocations=2 recoveries=2 stale_epoch_reject=12 partition_reject=8 sync_required_reject=6 frozen_reject=4 signature_reject=6 invalid_transition_reject=4 authority_restart_reject=4 foreign_ledger_reject=1 old_anchors=2 new_anchors=2 replay_noop=8 committed_events=12 uncertain_gap_events=4");
    }
    @Test void mutualNodeIdentityAndAuthorityFailover(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        var leaked=AuditSignedAnchorMock.keys();var approval=AuditSignedAnchorMock.keys();
        var ca=AuditSignedAnchorMock.keys();var rogue=AuditSignedAnchorMock.keys();
        var old=new AuditSignedAnchorMock(root.resolve("archive"),leaked.getPublic(),approval.getPublic());
        var witness=new AuditSignedAnchorMock(root.resolve("witness"),leaked.getPublic(),approval.getPublic());
        old.initialize();witness.initialize();
        var store=new AuditKeyRecoveryMock(old,witness,approval.getPublic());
        for(String ledger:LEDGERS){
            var a=AuditSignedAnchorMock.keys();var b=AuditSignedAnchorMock.keys();
            var n=AuditSignedAnchorMock.keys();var m=AuditSignedAnchorMock.keys();
            var ac=AuditNodeIdentityMock.issue("a","server",ledger,a.getPublic(),0,2000,ca.getPrivate());
            var bc=AuditNodeIdentityMock.issue("b","server",ledger,b.getPublic(),0,2000,ca.getPrivate());
            var nc=AuditNodeIdentityMock.issue("n","client",ledger,n.getPublic(),0,1000,ca.getPrivate());
            var mc=AuditNodeIdentityMock.issue("m","client",ledger,m.getPublic(),0,1000,ca.getPrivate());
            var gate=new AuditNodeIdentityMock(ledger,ca.getPublic(),Map.of("a",ac,"b",bc,"n",nc,"m",mc),
                Map.of("a",a.getPrivate(),"b",b.getPrivate()),store,"a");
            var primary=gate.active();
            pair(ledger);var first=point(head(reader,ledger));
            var historic=AuditSignedAnchorMock.signed(ledger,"k1",AuditAnchorFileStore.ZERO,first,leaked.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"n",null,historic)).isInstanceOf(java.io.IOException.class).hasMessage("certificate required");
            var fake=AuditNodeIdentityMock.issue("n","client",ledger,rogue.getPublic(),0,1000,rogue.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"n",fake,historic)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            var unknown=AuditNodeIdentityMock.issue("x","client",ledger,rogue.getPublic(),0,1000,ca.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"x",unknown,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity not allowed");
            var substituted=AuditNodeIdentityMock.issue("n","client",ledger,rogue.getPublic(),0,1000,ca.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"n",substituted,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity not allowed");
            assertThatThrownBy(()->gate.begin(primary,"m",nc,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity scope");
            assertThatThrownBy(()->gate.begin(primary,"a",ac,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity scope");
            var foreign=AuditNodeIdentityMock.issue("n","client","foreign",n.getPublic(),0,1000,ca.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"n",foreign,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity scope");
            var expired=AuditNodeIdentityMock.issue("n","client",ledger,n.getPublic(),0,100,ca.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"n",expired,historic)).isInstanceOf(java.io.IOException.class).hasMessage("certificate time");
            var premature=AuditNodeIdentityMock.issue("n","client",ledger,n.getPublic(),101,1000,ca.getPrivate());
            assertThatThrownBy(()->gate.begin(primary,"n",premature,historic)).isInstanceOf(java.io.IOException.class).hasMessage("certificate time");
            var hello=gate.begin(primary,"n",nc,historic);
            var forgedServer=new AuditNodeIdentityMock.Hello(primary,nc,ac,hello.nonce(),hello.epoch(),hello.payloadHash(),
                AuditSignedAnchorMock.sign(rogue.getPrivate(),"server|"+hello.body()));
            assertThatThrownBy(()->gate.clientProof(forgedServer,primary,n.getPrivate())).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            assertThatThrownBy(()->gate.clientProof(hello,new AuditNodeIdentityMock.Endpoint("b",primary.term()),n.getPrivate()))
                .isInstanceOf(java.io.IOException.class).hasMessage("unexpected server");
            var badProof=gate.clientProof(hello,primary,rogue.getPrivate());
            assertThatThrownBy(()->gate.finish(hello,badProof,historic)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            var valid=gate.begin(primary,"n",nc,historic);var proof=gate.clientProof(valid,primary,n.getPrivate());
            var altered=AuditSignedAnchorMock.signed(ledger,"k1",AuditAnchorFileStore.ZERO,new AuditAnchorFileStore.Point(2,BAD),leaked.getPrivate());
            assertThatThrownBy(()->gate.finish(valid,proof,altered)).isInstanceOf(java.io.IOException.class).hasMessage("payload mismatch");
            assertThat(old.history(ledger)).isEmpty();
            assertThat(gate.request(primary,nc,n.getPrivate(),historic)).isTrue();
            assertThat(witness.append(ledger,historic)).isTrue();
            var replay=gate.begin(primary,"m",mc,historic);var replayProof=gate.clientProof(replay,primary,m.getPrivate());
            assertThat(gate.finish(replay,replayProof,historic)).isFalse();
            assertThatThrownBy(()->gate.finish(replay,replayProof,historic)).isInstanceOf(java.io.IOException.class).hasMessage("session not current");
            var revokedSession=gate.begin(primary,"m",mc,historic);var revokedProof=gate.clientProof(revokedSession,primary,m.getPrivate());
            gate.revokeNode("m");
            assertThatThrownBy(()->gate.finish(revokedSession,revokedProof,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity not allowed");
            assertThatThrownBy(()->gate.begin(primary,"m",mc,historic)).isInstanceOf(java.io.IOException.class).hasMessage("identity not allowed");
            pair(ledger);var reviewed=point(head(reader,ledger));
            var oldValue=AuditSignedAnchorMock.signed(ledger,"k1",first,reviewed,leaked.getPrivate());
            gate.revokeSigning(primary,store.propose(ledger,approval.getPrivate()));
            var inflight=gate.begin(primary,"n",nc,oldValue);var inflightProof=gate.clientProof(inflight,primary,n.getPrivate());
            assertThatThrownBy(()->gate.promote("b")).isInstanceOf(java.io.IOException.class).hasMessage("leader still active");
            gate.fail(primary);
            assertThatThrownBy(()->gate.finish(inflight,inflightProof,oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("leader fenced");
            // A missing incident marker cannot be mistaken for a fresh epoch during failover.
            var rev=store.revPath(ledger);var saved=root.resolve(ledger+"-rev.saved");
            java.nio.file.Files.move(rev,saved);
            try{assertThatThrownBy(()->gate.promote("b")).isInstanceOf(java.io.IOException.class).hasMessage("incident state mismatch");}
            finally{java.nio.file.Files.move(saved,rev);}
            var secondary=gate.promote("b");assertThat(secondary.term()).isEqualTo(primary.term()+1);
            assertThatThrownBy(()->gate.finish(inflight,inflightProof,oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("leader fenced");
            assertThatThrownBy(()->gate.request(secondary,nc,n.getPrivate(),oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("revoked epoch frozen");
            assertThatThrownBy(()->gate.begin(secondary,"m",mc,oldValue)).isInstanceOf(java.io.IOException.class).hasMessage("identity not allowed");
            var fresh=AuditSignedAnchorMock.keys();
            assertThat(verify(ledger,anchor(reviewed))).isEqualTo(new Verdict(true,"OK"));
            var recovery=store.approve(ledger,reviewed,fresh.getPublic(),approval.getPrivate());
            gate.recoverSigning(secondary,recovery);
            pair(ledger);var latest=point(head(reader,ledger));
            var newId="recovery:"+AuditKeyRecoveryMock.keyId(fresh.getPublic());
            var next=AuditSignedAnchorMock.signed(ledger,newId,reviewed,latest,fresh.getPrivate());
            var pending=gate.begin(secondary,"n",nc,next);var pendingProof=gate.clientProof(pending,secondary,n.getPrivate());
            gate.fail(secondary);
            var race=Executors.newFixedThreadPool(2);
            AuditNodeIdentityMock.Endpoint recovered;
            try{
                var start=new CountDownLatch(1);
                java.util.function.Function<String,Callable<AuditNodeIdentityMock.Endpoint>> candidate=id->()->{
                    if(!start.await(5,TimeUnit.SECONDS))throw new AssertionError("promotion start timeout");
                    try{return gate.promote(id);}
                    catch(java.io.IOException blocked){
                        assertThat(blocked).hasMessage("leader still active");return null;
                    }
                };
                var one=race.submit(candidate.apply("a"));var two=race.submit(candidate.apply("b"));
                start.countDown();
                var left=one.get(5,TimeUnit.SECONDS);var right=two.get(5,TimeUnit.SECONDS);
                assertThat((left==null)^(right==null)).isTrue();
                recovered=left!=null?left:right;
            }finally{race.shutdownNow();}
            assertThat(gate.active()).isEqualTo(recovered);
            assertThat(recovered.term()).isEqualTo(secondary.term()+1);
            assertThatThrownBy(()->gate.finish(pending,pendingProof,next)).isInstanceOf(java.io.IOException.class).hasMessage("leader fenced");
            assertThatThrownBy(()->gate.begin(primary,"n",nc,next)).isInstanceOf(java.io.IOException.class).hasMessage("leader fenced");
            var impersonation=AuditSignedAnchorMock.signed(ledger,newId,reviewed,latest,leaked.getPrivate());
            assertThatThrownBy(()->gate.request(recovered,nc,n.getPrivate(),impersonation)).isInstanceOf(java.io.IOException.class).hasMessage("signature rejected");
            assertThat(gate.request(recovered,nc,n.getPrivate(),next)).isTrue();
            assertThat(gate.request(recovered,nc,n.getPrivate(),next)).isFalse();
            var expiring=gate.begin(recovered,"n",nc,next);var expiringProof=gate.clientProof(expiring,recovered,n.getPrivate());
            gate.advanceClock(1000);
            assertThatThrownBy(()->gate.finish(expiring,expiringProof,next)).isInstanceOf(java.io.IOException.class).hasMessage("certificate time");
            assertThat(old.history(ledger)).containsExactly(historic);
            assertThat(store.history(ledger)).containsExactly(next);
            assertThat(store.readRecovery(ledger).body()).endsWith("UNCERTAIN_GAP");
            assertThat(verify(ledger,anchor(latest))).isEqualTo(new Verdict(true,"OK"));
            assertThat(head(reader,ledger).seq()).isEqualTo(6L);
        }
        System.out.println("W3_NODE_IDENTITY ledgers=2 client_nodes=4 authority_nodes=4 failovers=4 missing_cert_reject=2 rogue_ca_reject=2 unlisted_or_substituted_reject=4 scope_reject=6 cert_time_reject=6 server_proof_reject=4 client_proof_reject=2 payload_reject=2 session_replay_reject=2 node_revocation_reject=6 split_leader_reject=4 old_leader_reject=8 incident_rollback_reject=2 frozen_reject=2 old_signer_reject=2 old_anchors=2 new_anchors=2 replay_noop=4 committed_events=12 uncertain_gap_events=4");
    }
    Process electionWorker(java.nio.file.Path dir,String ledger,String node,String mode,String digest,long term)throws Exception{
        var process=new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xmx64m","-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
            AuditTermElectionWorker.class.getName(),ledger,node,mode,dir.toString(),
            owner.queryForObject("SHOW data_directory",String.class),digest,Long.toString(term))
            .redirectErrorStream(true).redirectOutput(dir.resolve(mode+"-"+node+".log").toFile()).start();
        return process;
    }
    void electionExit(Process p,int expected)throws Exception{
        assertThat(p.waitFor(15,TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).isEqualTo(expected);
    }
    void electionUnlocked(String ledger)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(owner.queryForObject("SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND classid=? AND objid=? AND granted",
            Long.class,AuditTermElectionWorker.LOCK_NAMESPACE,AuditTermElectionWorker.lockId(ledger))!=0){
            if(System.nanoTime()>deadline)throw new AssertionError("leader lock not released");
            Thread.sleep(20);
        }
    }
    long electionTerm(String ledger){
        return owner.queryForObject("SELECT term FROM app.mrr_test_election_term WHERE ledger=?",Long.class,ledger);
    }
    @Test void multiJvmElectionPersistentTermAndCoordinatorCrash(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        owner.execute("CREATE TABLE app.mrr_test_election_term(ledger text PRIMARY KEY,term bigint NOT NULL CHECK(term>=0),leader text NOT NULL)");
        var children=new ArrayList<Process>();
        try{
            owner.execute("""
                CREATE TABLE app.mrr_test_election_effect(ledger text NOT NULL,operation text NOT NULL,
                term bigint NOT NULL,leader text NOT NULL,digest text NOT NULL,PRIMARY KEY(ledger,operation),UNIQUE(ledger,term))
                """);
            for(String ledger:LEDGERS){
                owner.update("INSERT INTO app.mrr_test_election_term VALUES (?,0,'none')",ledger);
                pair(ledger);var first=point(head(reader,ledger));
                var dir=java.nio.file.Files.createDirectory(root.resolve(ledger));
                var candidates=List.of("a","b","c");
                var competing=new LinkedHashMap<String,Process>();
                for(String node:candidates){
                    var p=electionWorker(dir,ledger,node,"race",first.digest(),0);
                    children.add(p);competing.put(node,p);
                }
                for(String node:candidates)AuditTermElectionWorker.waitFile(dir.resolve("ready-"+node));
                AuditTermElectionWorker.signal(dir.resolve("start"),"GO");
                String winner=null;int losers=0;
                for(String node:candidates){
                    var result=dir.resolve("result-race-"+node);AuditTermElectionWorker.waitFile(result);
                    String outcome=java.nio.file.Files.readString(result);
                    if(outcome.equals("WON|1")){assertThat(winner).isNull();winner=node;}
                    else{assertThat(outcome).isEqualTo("LOST");losers++;electionExit(competing.get(node),0);}
                }
                assertThat(losers).isEqualTo(2);assertThat(winner).isNotNull();
                assertThat(electionTerm(ledger)).isEqualTo(1);
                assertThat(owner.queryForObject("SELECT leader FROM app.mrr_test_election_term WHERE ledger=?",String.class,ledger)).isEqualTo(winner);
                assertThat(competing.get(winner).isAlive()).isTrue();
                assertThat(owner.queryForObject("SELECT count(*) FROM app.mrr_test_election_effect WHERE ledger=?",Long.class,ledger)).isEqualTo(1);
                competing.get(winner).destroyForcibly();
                assertThat(competing.get(winner).waitFor(10,TimeUnit.SECONDS)).isTrue();
                assertThat(competing.get(winner).exitValue()).isNotZero();
                electionUnlocked(ledger);
                pair(ledger);var second=point(head(reader,ledger));
                var before=electionWorker(dir,ledger,"before","before",second.digest(),0);children.add(before);electionExit(before,41);
                electionUnlocked(ledger);
                assertThat(electionTerm(ledger)).isEqualTo(1);
                assertThat(owner.queryForObject("SELECT count(*) FROM app.mrr_test_election_effect WHERE ledger=?",Long.class,ledger)).isEqualTo(1);
                var after=electionWorker(dir,ledger,"after","after",second.digest(),0);children.add(after);electionExit(after,42);
                electionUnlocked(ledger);
                assertThat(electionTerm(ledger)).isEqualTo(2);
                assertThat(java.nio.file.Files.exists(dir.resolve("result-after-after"))).isFalse();
                assertThat(owner.queryForObject("SELECT digest FROM app.mrr_test_election_effect WHERE ledger=? AND operation='term-2' AND term=2 AND leader='after'",
                    String.class,ledger)).isEqualTo(second.digest());
                pair(ledger);var third=point(head(reader,ledger));
                var next=electionWorker(dir,ledger,"next","hold",third.digest(),0);children.add(next);
                var result=dir.resolve("result-hold-next");AuditTermElectionWorker.waitFile(result);
                assertThat(java.nio.file.Files.readString(result)).isEqualTo("WON|3");
                assertThat(electionTerm(ledger)).isEqualTo(3);
                var stale1=electionWorker(dir,ledger,winner,"stale",third.digest(),1);children.add(stale1);electionExit(stale1,0);
                var stale2=electionWorker(dir,ledger,"after","stale",third.digest(),2);children.add(stale2);electionExit(stale2,0);
                assertThat(java.nio.file.Files.readString(dir.resolve("result-stale-"+winner))).isEqualTo("STALE");
                assertThat(java.nio.file.Files.readString(dir.resolve("result-stale-after"))).isEqualTo("STALE");
                assertThat(owner.queryForList("SELECT term FROM app.mrr_test_election_effect WHERE ledger=? ORDER BY term",Long.class,ledger)).containsExactly(1L,2L,3L);
                assertThat(owner.queryForList("SELECT digest FROM app.mrr_test_election_effect WHERE ledger=? ORDER BY term",String.class,ledger))
                    .containsExactly(first.digest(),second.digest(),third.digest());
                assertThat(verify(ledger,anchor(third))).isEqualTo(new Verdict(true,"OK"));
                AuditTermElectionWorker.signal(dir.resolve("release-next"),"GO");electionExit(next,0);electionUnlocked(ledger);
            }
            assertThat(children).hasSize(16);
            assertThat(children.stream().map(Process::pid).distinct().count()).isEqualTo(16);
            assertThat(children.stream().noneMatch(Process::isAlive)).isTrue();
            assertThat(owner.queryForObject("SELECT count(*) FROM app.mrr_test_election_effect",Long.class)).isEqualTo(6);
            System.out.println("W3_TERM_ELECTION ledgers=2 child_jvm=16 election_races=2 contenders=6 winners=2 loser_reject=4 leader_kill=2 before_commit_crash=2 after_commit_crash=2 rollback_term=2 ack_loss_reconciled=2 committed_terms=6 recovered_leaders=4 stale_term_reject=4 committed_effects=6 synthetic_events=12 alive_children=0");
        }finally{
            for(var p:children)if(p.isAlive()){p.destroyForcibly();assertThat(p.waitFor(10,TimeUnit.SECONDS)).isTrue();}
            owner.execute("DROP TABLE IF EXISTS app.mrr_test_election_effect,app.mrr_test_election_term");
        }
    }
    @Test void threeReplicaMajorityPartitionAndReconciliation()throws Exception{
        for(String ledger:LEDGERS){
            var quorum=new AuditQuorumMock();
            pair(ledger);var first=point(head(reader,ledger));
            assertThat(quorum.elect(0,1)).isTrue();
            assertThat(quorum.elect(1,1)).isFalse();
            assertThat(quorum.node(2).voteFor(quorum.node(1),1)).isFalse();
            assertThat(quorum.propose(0,1,"first",first,false)).isTrue();
            for(var replica:quorum.replicas)assertThat(replica.applied()).containsExactly(new AuditQuorumMock.Entry(1,"first",first));
            pair(ledger);var second=point(head(reader,ledger));
            quorum.isolate(0);
            var divergent=new AuditAnchorFileStore.Point(second.seq(),BAD);
            assertThatThrownBy(()->quorum.propose(0,1,"divergent",divergent,false))
                .isInstanceOf(java.io.IOException.class).hasMessage("no quorum");
            assertThat(quorum.node(0).log).hasSize(2);
            assertThat(quorum.node(0).applied()).hasSize(1);
            assertThatThrownBy(()->quorum.propose(0,1,"first",first,false))
                .isInstanceOf(java.io.IOException.class).hasMessage("no quorum");
            assertThat(quorum.elect(1,2)).isTrue();
            assertThatThrownBy(()->quorum.propose(1,2,"second",second,true))
                .isInstanceOf(java.io.IOException.class).hasMessage("commit acknowledgement lost");
            assertThat(quorum.node(1).applied()).hasSize(2);
            assertThat(quorum.node(2).log).hasSize(2);
            assertThat(quorum.node(2).applied()).hasSize(1);
            // Leader 1 disappears before notifying its follower of the commit.
            quorum.isolate(1);
            assertThat(quorum.elect(0,3)).isFalse(); // stale log cannot obtain fresh node's vote
            assertThat(quorum.elect(2,4)).isTrue();
            pair(ledger);var third=point(head(reader,ledger));
            assertThat(quorum.propose(2,4,"third",third,false)).isTrue();
            assertThat(quorum.node(2).applied()).containsExactly(
                new AuditQuorumMock.Entry(1,"first",first),new AuditQuorumMock.Entry(2,"second",second),
                new AuditQuorumMock.Entry(4,"third",third));
            assertThat(quorum.node(0).applied()).isEqualTo(quorum.node(2).applied());
            assertThat(quorum.node(0).log).noneMatch(e->e.operation().equals("divergent"));
            assertThat(quorum.propose(2,4,"second",second,false)).isFalse();
            assertThatThrownBy(()->quorum.propose(2,4,"second",divergent,false))
                .isInstanceOf(java.io.IOException.class).hasMessage("operation conflict");
            quorum.splitAll();
            pair(ledger);var fourth=point(head(reader,ledger));
            assertThatThrownBy(()->quorum.propose(2,4,"uncommitted",fourth,false))
                .isInstanceOf(java.io.IOException.class).hasMessage("no quorum");
            assertThat(quorum.node(2).applied()).hasSize(3);
            assertThatThrownBy(()->quorum.propose(1,2,"second",second,false))
                .isInstanceOf(java.io.IOException.class).hasMessage("no quorum");
            assertThat(quorum.elect(0,5)).isFalse();
            quorum.heal();
            assertThat(quorum.elect(0,6)).isTrue();
            assertThat(quorum.propose(0,6,"fourth",fourth,false)).isTrue();
            quorum.reconcile(0,6);
            var expected=List.of(new AuditQuorumMock.Entry(1,"first",first),new AuditQuorumMock.Entry(2,"second",second),
                new AuditQuorumMock.Entry(4,"third",third),new AuditQuorumMock.Entry(6,"fourth",fourth));
            for(var replica:quorum.replicas){
                assertThat(replica.log).containsExactlyElementsOf(expected);
                assertThat(replica.applied()).containsExactlyElementsOf(expected);
                assertThat(replica.term).isEqualTo(6);
            }
            assertThatThrownBy(()->quorum.propose(1,2,"stale",fourth,false)).isInstanceOf(java.io.IOException.class).hasMessage("stale leader");
            assertThatThrownBy(()->quorum.propose(2,4,"stale",fourth,false)).isInstanceOf(java.io.IOException.class).hasMessage("stale leader");
            assertThat(quorum.propose(0,6,"fourth",fourth,false)).isFalse();
            for(var e:expected)assertThat(verify(ledger,anchor(e.point()))).isEqualTo(new Verdict(true,"OK"));
            assertThat(head(reader,ledger).seq()).isEqualTo(8L);
        }
        System.out.println("W3_QUORUM ledgers=2 replicas=6 partition_2_1=4 partition_1_1_1=2 election_success=8 election_reject=6 double_vote_reject=2 no_quorum_reject=8 stale_leader_reject=4 conflicting_operation_reject=2 lost_ack=2 recovered_commits=2 divergent_suffix_removed=4 replay_noop=4 logical_commits=8 replica_entries=24 synthetic_events=16");
    }
    @Test void asynchronousReorderingAndDirectionalPartition()throws Exception{
        for(String ledger:LEDGERS){
            var q=new AuditAsyncQuorumMock();
            var V=AuditAsyncQuorumMock.Kind.VOTE;var VA=AuditAsyncQuorumMock.Kind.VOTE_ACK;
            var A=AuditAsyncQuorumMock.Kind.APPEND;var AA=AuditAsyncQuorumMock.Kind.APPEND_ACK;
            var accepted=AuditAsyncQuorumMock.Result.ACCEPTED;var stale=AuditAsyncQuorumMock.Result.STALE;
            var dropped=AuditAsyncQuorumMock.Result.DROPPED;var duplicate=AuditAsyncQuorumMock.Result.DUPLICATE;
            var delayed=AuditAsyncQuorumMock.Result.DELAYED;
            q.election(0,1);
            var vote=q.take(V,0,1);assertThat(q.deliver(vote)).isEqualTo(accepted);
            assertThat(q.deliver(vote)).isEqualTo(accepted);
            var voteAck=q.take(VA,1,0);var repeatedVoteAck=q.take(VA,1,0);
            assertThat(q.deliver(voteAck)).isEqualTo(AuditAsyncQuorumMock.Result.ELECTED);
            assertThat(q.deliver(repeatedVoteAck)).isEqualTo(AuditAsyncQuorumMock.Result.REJECTED);
            var lateVote=q.delay(q.take(V,0,2),5);
            assertThat(q.deliver(lateVote)).isEqualTo(delayed);
            pair(ledger);var first=point(head(reader,ledger));
            q.propose(0,"first",first);
            var oldAppend=q.delay(q.take(A,0,2),5);
            assertThat(q.deliver(oldAppend)).isEqualTo(delayed);
            var append=q.take(A,0,1);assertThat(q.deliver(append)).isEqualTo(accepted);
            assertThat(q.deliver(append)).isEqualTo(duplicate);
            var ack=q.take(AA,1,0);var repeatedAck=q.take(AA,1,0);
            assertThat(q.deliver(ack)).isEqualTo(AuditAsyncQuorumMock.Result.COMMITTED);
            assertThat(q.deliver(repeatedAck)).isEqualTo(duplicate);
            q.broadcast(0);
            assertThat(q.deliver(ack)).isEqualTo(stale);
            assertThat(q.deliver(q.take(A,0,2))).isEqualTo(accepted);
            assertThat(q.deliver(q.take(A,0,1))).isEqualTo(accepted);
            assertThat(q.deliver(q.take(AA,2,0))).isEqualTo(accepted);
            assertThat(q.deliver(q.take(AA,1,0))).isEqualTo(accepted);
            q.advance(5);
            assertThat(q.deliver(oldAppend)).isEqualTo(stale);
            assertThat(q.node(2).applied()).containsExactly(new AuditQuorumMock.Entry(1,"first",first));
            // The delayed vote advertises an empty log; the follower now has a fresher log.
            assertThat(q.deliver(lateVote)).isEqualTo(AuditAsyncQuorumMock.Result.REJECTED);
            var oldVoteAck=q.delay(q.take(VA,2,0),10);
            assertThat(oldVoteAck.ok()).isFalse();
            assertThat(q.deliver(oldVoteAck)).isEqualTo(delayed);
            pair(ledger);var second=point(head(reader,ledger));
            q.block(1,0);q.block(0,2); // only one direction of each pair
            q.propose(0,"second",second);
            assertThat(q.deliver(q.take(A,0,1))).isEqualTo(accepted);
            var lateAck=q.delay(q.take(AA,1,0),10);
            assertThat(q.deliver(q.take(A,0,2))).isEqualTo(dropped);
            q.advance(10);
            assertThat(q.deliver(lateAck)).isEqualTo(dropped);
            assertThat(q.node(0).applied()).hasSize(1);
            assertThat(q.node(1).log).hasSize(2);
            assertThat(q.node(2).log).hasSize(1);
            q.election(1,2);
            assertThat(q.deliver(q.take(V,1,0))).isEqualTo(dropped);
            assertThat(q.deliver(q.take(V,1,2))).isEqualTo(accepted);
            assertThat(q.deliver(q.take(VA,2,1))).isEqualTo(AuditAsyncQuorumMock.Result.ELECTED);
            pair(ledger);var third=point(head(reader,ledger));
            q.propose(1,"third",third);
            var oldToZero=q.delay(q.take(A,1,0),3);
            assertThat(q.deliver(oldToZero)).isEqualTo(delayed);
            assertThat(q.deliver(q.take(A,1,2))).isEqualTo(accepted);
            assertThat(q.deliver(q.take(AA,2,1))).isEqualTo(AuditAsyncQuorumMock.Result.COMMITTED);
            assertThat(q.node(1).applied()).hasSize(3);
            assertThat(q.node(0).applied()).hasSize(1);
            q.heal();q.advance(3);
            assertThat(q.deliver(oldToZero)).isEqualTo(accepted);
            assertThat(q.node(0).leader).isFalse();
            assertThat(q.deliver(lateAck)).isEqualTo(stale);
            assertThat(q.deliver(oldVoteAck)).isEqualTo(stale);
            assertThat(q.deliver(q.take(AA,0,1))).isEqualTo(accepted);
            q.broadcast(1);
            var finalZero=q.take(A,1,0);var finalTwo=q.take(A,1,2);
            assertThat(q.deliver(finalTwo)).isEqualTo(accepted);
            assertThat(q.deliver(finalZero)).isEqualTo(accepted);
            assertThat(q.deliver(finalZero)).isEqualTo(duplicate);
            assertThat(q.deliver(q.take(AA,0,1))).isEqualTo(accepted);
            assertThat(q.deliver(q.take(AA,0,1))).isEqualTo(duplicate);
            assertThat(q.deliver(q.take(AA,2,1))).isEqualTo(accepted);
            assertThat(q.deliver(oldToZero)).isEqualTo(stale);
            assertThat(q.deliver(append)).isEqualTo(stale);
            assertThat(q.pending()).isZero();
            var expected=List.of(new AuditQuorumMock.Entry(1,"first",first),new AuditQuorumMock.Entry(1,"second",second),
                new AuditQuorumMock.Entry(2,"third",third));
            for(var node:q.nodes){
                assertThat(node.term).isEqualTo(2);
                assertThat(node.log).containsExactlyElementsOf(expected);
                assertThat(node.applied()).containsExactlyElementsOf(expected);
            }
            for(var e:expected)assertThat(verify(ledger,anchor(e.point()))).isEqualTo(new Verdict(true,"OK"));
            assertThat(head(reader,ledger).seq()).isEqualTo(6L);
        }
        System.out.println("W3_ASYNC_QUORUM ledgers=2 replicas=6 directed_link_faults=4 delayed_checks=8 dropped_messages=6 stale_messages=12 delayed_vote_reject=2 duplicate_append=4 duplicate_ack=4 repeated_vote_reply_reject=2 elected=4 majority_commit_rounds=4 isolated_commit_reject=2 recovered_prefix=2 logical_commits=6 replica_entries=18 synthetic_events=12 pending_messages=0");
    }
    enum Mutation { PAYLOAD, MIDDLE_DELETE, UNCHAINED_INSERT, DIGEST, PREVIOUS, CHAIN_DELETE, HEAD, COHERENT_TAIL_DELETE, COHERENT_REWRITE }
    static Stream<org.junit.jupiter.params.provider.Arguments> cases(){
        return LEDGERS.stream().flatMap(l->Arrays.stream(Mutation.values()).map(m->org.junit.jupiter.params.provider.Arguments.of(l,m)));
    }
    String eventKeyAt(String ledger,long seq){
        return owner.queryForObject("SELECT event_key FROM app.mrr_test_audit_chain WHERE ledger=? AND seq=?",String.class,ledger,seq);
    }
    void editPayload(String ledger,String eventKey){
        String change=ledger.equals("w2")?"observed_at=observed_at+interval '1 second'":"route='/synthetic-tampered'";
        assertThat(owner.update("UPDATE "+table(ledger)+" SET "+change+" WHERE "+key(ledger)+"=?",eventKey)).isEqualTo(1);
    }
    @ParameterizedTest
    @MethodSource("cases")
    void committedTamperDetected(String ledger,Mutation mutation){
        pair(ledger);pair(ledger);pair(ledger);
        Anchor trusted=head(reader,ledger);
        assertThat(trusted.seq()).isEqualTo(6);
        assertThat(verify(ledger,trusted).valid()).isTrue();
        String middle=eventKeyAt(ledger,3),tail=eventKeyAt(ledger,6);
        // Owner mutations commit in isolated DB; independent verifier observes them on its own connection.
        String expected=switch(mutation){
            case PAYLOAD -> {editPayload(ledger,middle);yield "DIGEST";}
            case MIDDLE_DELETE -> {assertThat(owner.update("DELETE FROM "+table(ledger)+" WHERE "+key(ledger)+"=?",middle)).isEqualTo(1);yield "COVERAGE";}
            case UNCHAINED_INSERT -> {
                owner.execute("ALTER TABLE "+table(ledger)+" DISABLE TRIGGER mrr_test_audit_chain_after_insert");
                UUID id=ledger.equals("w2")?seedCommand():UUID.randomUUID();
                try{assertThat(append(owner,ledger,id,false,false)).isEqualTo(1);}
                finally{owner.execute("ALTER TABLE "+table(ledger)+" ENABLE TRIGGER mrr_test_audit_chain_after_insert");}
                yield "COVERAGE";
            }
            case DIGEST -> {owner.update("UPDATE app.mrr_test_audit_chain SET digest=? WHERE ledger=? AND seq=3",BAD,ledger);yield "DIGEST";}
            case PREVIOUS -> {owner.update("UPDATE app.mrr_test_audit_chain SET previous_digest=? WHERE ledger=? AND seq=3",BAD,ledger);yield "LINK";}
            case CHAIN_DELETE -> {owner.update("DELETE FROM app.mrr_test_audit_chain WHERE ledger=? AND seq=3",ledger);yield "COVERAGE";}
            case HEAD -> {owner.update("UPDATE app.mrr_test_audit_head SET digest=? WHERE ledger=?",BAD,ledger);yield "HEAD";}
            case COHERENT_TAIL_DELETE -> {
                owner.update("DELETE FROM "+table(ledger)+" WHERE "+key(ledger)+"=?",tail);
                owner.update("DELETE FROM app.mrr_test_audit_chain WHERE ledger=? AND seq=6",ledger);
                owner.update("UPDATE app.mrr_test_audit_head h SET seq=5,digest=c.digest FROM app.mrr_test_audit_chain c WHERE h.ledger=? AND c.ledger=h.ledger AND c.seq=5",ledger);
                assertThat(verify(ledger,null).valid()).isTrue();
                yield "ANCHOR";
            }
            case COHERENT_REWRITE -> {
                editPayload(ledger,tail);
                String sql="""
                    UPDATE app.mrr_test_audit_chain c SET digest=encode(sha256(convert_to(
                    jsonb_build_array('mrr-audit-chain-v1',c.ledger,c.seq,c.previous_digest,to_jsonb(e))::text,'UTF8')),'hex')
                    FROM %s e WHERE c.ledger=? AND c.seq=6 AND c.event_key=(%s)
                    """.formatted(table(ledger),key(ledger));
                transaction(ds,false).executeWithoutResult(t->{
                    owner.execute("SET LOCAL TIME ZONE 'UTC'");owner.execute("SET LOCAL DateStyle='ISO, YMD'");
                    assertThat(owner.update(sql,ledger)).isEqualTo(1);
                    owner.update("UPDATE app.mrr_test_audit_head h SET digest=c.digest FROM app.mrr_test_audit_chain c WHERE h.ledger=? AND c.ledger=h.ledger AND c.seq=6",ledger);
                });
                assertThat(verify(ledger,null).valid()).isTrue();
                yield "ANCHOR";
            }
        };
        assertThat(verify(ledger,trusted)).isEqualTo(new Verdict(false,expected));
        System.out.printf("W3_AUDIT_TAMPER ledger=%s mutation=%s detected=%s%n",ledger,mutation,expected);
    }
}
