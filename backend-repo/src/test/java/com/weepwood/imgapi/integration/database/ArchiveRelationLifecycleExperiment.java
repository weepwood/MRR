package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Test-only bounded relation candidate; no production bean, migration or HTTP route. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,com.weepwood.imgapi.service.ArchiveReadAssemblyService.class,
    com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.class,
    com.weepwood.imgapi.repository.ArchiveReadObservationRepository.class,
    com.weepwood.imgapi.service.impl.SearchServiceImpl.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveRelationLifecycleExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired MedicalAccess access;
    @Autowired PlatformTransactionManager manager;
    @Autowired com.weepwood.imgapi.service.ArchiveReadAssemblyService reader;
    enum Family {
        SCAN("mr_scan"), BOX("mr_archive_box_record"), STATISTICS("mr_statistics"), PATIENT("mr_patient");
        final String table;
        Family(String table){this.table=table;}
    }
    enum Action { ATTACH, CORRECT, DETACH, REASSIGN, MERGE_CANDIDATE, SPLIT_CANDIDATE, COMPENSATE }
    record Move(Family family,long id,Long before,Long after,String bah,String sjh){}
    record Plan(UUID id,Action action,List<Move> moves,String expected,UUID original){}
    static final String BAH="10460001", A="7460001", B="7460002", C="7460003";
    static final String ORD="app.mrr_test_relation_order", EVT="app.mrr_test_relation_event";
    static final List<String> TABLES=List.of("mr_archive","mr_archive_box_record","mr_patient","mr_scan","mr_statistics");
    static final Map<String,String> TRIGGERS=Map.of("mr_scan","trg_mr_scan_resolve_archive","mr_archive_box_record","trg_archive_box_resolve_archive","mr_statistics","trg_mr_statistics_sync_archive");
    final Map<Family,Long> ids=new EnumMap<>(Family.class);
    final List<Long> actors=new ArrayList<>();
    final Map<String,String> definitions=new TreeMap<>();
    final Map<String,String> linkDefinitions=new TreeMap<>();
    long a,b,c,proposer,approver,third,nurse;
    boolean guarded,enabled;
    TransactionTemplate tx;
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.relation.lifecycle.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches(SyntheticPostgresLab::matches, "isolated runner data directory");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String t:TABLES)assertThat(count(t)).isZero();
        // Earlier fixtures leave dead tuples and stale statistics even when these tables
        // are empty. Finish their maintenance before seeding the next NOWAIT experiment.
        db.execute("VACUUM (ANALYZE) app."+String.join(", app.",TABLES));
        guarded=true;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(10);
        // Only in this new empty synthetic cluster. Old trigger behavior is not silently
        // presented as compatible: the candidate requires explicit source ownership.
        for(var e:TRIGGERS.entrySet()){
            definitions.put(e.getKey(),db.queryForObject("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid=?::regclass AND tgname=?",String.class,"app."+e.getKey(),e.getValue()));
            db.execute("ALTER TABLE app."+e.getKey()+" DISABLE TRIGGER "+e.getValue());
            // The synthetic candidate deliberately moves statistics, which production now vetoes.
            // Keep the new protections on the normal Flyway, writer and archive ticket tests.
            linkDefinitions.put(e.getKey(), db.queryForObject("""
                    SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid=?::regclass
                      AND tgname='zz_mrr_archive_link' AND tgenabled='O'
                    """, String.class, "app."+e.getKey()));
            db.execute("ALTER TABLE app."+e.getKey()+" DISABLE TRIGGER zz_mrr_archive_link");
        }
        db.execute("""
            CREATE TABLE app.mrr_test_relation_order(
              id uuid PRIMARY KEY, action text NOT NULL, plan_hash text NOT NULL,
              proposer bigint NOT NULL, approver bigint, approved_at timestamptz,
              state text NOT NULL CHECK(state IN ('PROPOSED','APPROVED','APPLIED','FAILED')),
              applied_snapshot text, inverse_hash text, original uuid UNIQUE REFERENCES app.mrr_test_relation_order,
              CHECK(approver IS NULL OR proposer<>approver));
            CREATE TABLE app.mrr_test_relation_event(
              id uuid REFERENCES app.mrr_test_relation_order, phase text, actor bigint NOT NULL,
              observation text NOT NULL, PRIMARY KEY(id,phase));
            """);
        a=master(A);b=master(B);c=master(C);
        proposer=actor("ADMIN");approver=actor("ADMIN");third=actor("ADMIN");nurse=actor("NURSE");
        for(Family f:Family.values())ids.put(f,source(f,A,null));
    }
    @AfterEach void cleanup(){
        AuthContext.clear();
        if(!guarded)return;
        db.execute("DROP TABLE IF EXISTS "+EVT+","+ORD);
        for(Family f:Family.values())db.update("DELETE FROM app."+f.table);
        db.update("DELETE FROM app.mr_archive");
        for(var e:definitions.entrySet()){
            db.execute("ALTER TABLE app."+e.getKey()+" ENABLE TRIGGER "+TRIGGERS.get(e.getKey()));
            assertThat(db.queryForObject("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid=?::regclass AND tgname=? AND tgenabled='O'",String.class,"app."+e.getKey(),TRIGGERS.get(e.getKey()))).isEqualTo(e.getValue());
        }
        for(var e:linkDefinitions.entrySet()) {
            db.execute("ALTER TABLE app."+e.getKey()+" ENABLE TRIGGER zz_mrr_archive_link");
            assertThat(db.queryForObject("""
                    SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid=?::regclass
                      AND tgname='zz_mrr_archive_link' AND tgenabled='O'
                    """,String.class,"app."+e.getKey())).isEqualTo(e.getValue());
        }

        for(long id:actors)db.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
    }
    long count(String t){return db.queryForObject("SELECT count(*) FROM app."+t,Long.class);}
    long master(String sjh){return db.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES (?,?) RETURNING id",Long.class,BAH,sjh);}
    long actor(String role){
        long id=db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-relation-"+UUID.randomUUID(),role);
        actors.add(id);return id;
    }
    void as(long id){var user=new AuthSession();user.setId(id);AuthContext.setCurrentUser(user);}
    long authorized(){return access.requireCurrentWrite("system:manage","record:manage").getId();}
    long source(Family f,String sjh,Long link){
        String extra=switch(f){case SCAN -> ",filename,uploadflag,pages";case BOX -> ",box_no,remark";case STATISTICS -> ",patientname,pages";case PATIENT -> ",name,department";};
        String values=switch(f){case SCAN -> ",'synthetic.png',1,7";case BOX -> ",'synthetic','fact'";case STATISTICS -> ",'synthetic',8";case PATIENT -> ",'synthetic','fact'";};
        return db.queryForObject("INSERT INTO app."+f.table+"(bah,sjh,archive_id"+extra+") VALUES (?,?,?"+values+") RETURNING id",Long.class,BAH,sjh,link);
    }
    String snapshot(boolean version){
        var rows=new ArrayList<String>();
        for(String table:TABLES)rows.addAll(db.queryForList("SELECT jsonb_build_array(?,to_jsonb(t)"+(version?",t.xmin::text":"")+")::text FROM app."+table+" t ORDER BY id",String.class,table));
        return String.join("\n",rows);
    }
    String hash(String s){
        return db.queryForObject("SELECT encode(sha256(convert_to(?,'UTF8')),'hex')",String.class,s);
    }
    void locks(){
        // Deliberately conservative lab-only table fences; not a production scaling proposal.
        for(String table:TABLES)db.execute("LOCK TABLE app."+table+" IN SHARE ROW EXCLUSIVE MODE NOWAIT");
    }
    Plan plan(Action action,List<Move> moves){return new Plan(UUID.randomUUID(),action,List.copyOf(moves),hash(snapshot(true)),null);}
    Move move(Family f,Long from,Long to,String sjh){return new Move(f,ids.get(f),from,to,BAH,sjh);}
    // Length-prefixed fields distinguish null and arbitrary source strings.
    String movesDigest(List<Move> moves){
        var out=new StringBuilder();
        for(Move m:moves)for(Object value:Arrays.asList(m.family,m.id,m.before,m.after,m.bah,m.sjh)){
            String s=Objects.toString(value,null);
            if(s==null)out.append("-1:");
            else out.append(s.length()).append(':').append(s);
        }
        return hash(out.toString());
    }
    String digest(Plan p){return hash(p.id+"|"+p.action+"|"+p.expected+"|"+p.original+"|"+movesDigest(p.moves));}
    void validatePlan(Plan p){
        if(p.moves.isEmpty()||p.moves.size()>16||p.moves.stream().map(m->m.family+":"+m.id).distinct().count()!=p.moves.size()
            ||p.moves.stream().anyMatch(m->m.id<=0||m.before!=null&&m.before<=0||m.after!=null&&m.after<=0)
            ||(p.action==Action.COMPENSATE)!=(p.original!=null))throw new IllegalStateException("INVALID_PLAN");
        if(p.action!=Action.COMPENSATE){
            for(Move m:p.moves){
                boolean ok=switch(p.action){
                    case ATTACH -> m.before==null&&m.after!=null;
                    case DETACH -> m.before!=null&&m.after==null;
                    case CORRECT,REASSIGN,MERGE_CANDIDATE,SPLIT_CANDIDATE -> m.before!=null&&m.after!=null&&!Objects.equals(m.before,m.after);
                    default -> false;
                };
                if(!ok)throw new IllegalStateException("INVALID_TRANSITION");
            }
        }
        if(p.action==Action.MERGE_CANDIDATE||p.action==Action.SPLIT_CANDIDATE){
            Move first=p.moves.getFirst();
            if(p.moves.size()<2||p.moves.stream().anyMatch(m->!Objects.equals(m.before,first.before)||!Objects.equals(m.after,first.after)))
                throw new IllegalStateException("INVALID_GROUP");
            long members=0;
            for(Family f:Family.values())members+=db.queryForObject("SELECT count(*) FROM app."+f.table+" WHERE archive_id=?",Long.class,first.before);
            if(p.action==Action.MERGE_CANDIDATE&&members!=p.moves.size()||p.action==Action.SPLIT_CANDIDATE&&members<=p.moves.size())
                throw new IllegalStateException("MEMBERSHIP_SCOPE");
        }
    }
    void event(UUID id,String phase,long actor,String result){db.update("INSERT INTO "+EVT+" VALUES (?,?,?,?)",id,phase,actor,result);}
    String state(Plan p){return db.queryForObject("SELECT state FROM "+ORD+" WHERE id=?",String.class,p.id);}
    void propose(Plan p){
        if(!enabled)throw new IllegalStateException("OFF");
        tx.executeWithoutResult(t->{
            long actor=authorized();locks();
            if(!p.expected.equals(hash(snapshot(true))))throw new IllegalStateException("STALE_PLAN");
            validatePlan(p);
            if(p.original!=null){
                var original=db.queryForMap("SELECT state,applied_snapshot,inverse_hash FROM "+ORD+" WHERE id=?",p.original);
                if(!"APPLIED".equals(original.get("state"))||!p.expected.equals(original.get("applied_snapshot"))
                    ||!movesDigest(p.moves).equals(original.get("inverse_hash")))throw new IllegalStateException("COMPENSATION_STALE_OR_CHANGED");
            }
            db.update("INSERT INTO "+ORD+"(id,action,plan_hash,proposer,state,original) VALUES (?,?,?,?,'PROPOSED',?)",p.id,p.action.name(),digest(p),actor,p.original);
            event(p.id,"PROPOSE",actor,"PROPOSED");
        });
    }
    void approve(Plan p){
        if(!enabled)throw new IllegalStateException("OFF");
        tx.executeWithoutResult(t->{
            long actor=authorized();locks();
            if(!p.expected.equals(hash(snapshot(true))))throw new IllegalStateException("STALE_PLAN");
            if(db.update("UPDATE "+ORD+" SET approver=?,approved_at=clock_timestamp(),state='APPROVED' WHERE id=? AND plan_hash=? AND proposer<>? AND state='PROPOSED'",actor,p.id,digest(p),actor)!=1)
                throw new IllegalStateException("APPROVAL_DENIED");
            event(p.id,"APPROVE",actor,"APPROVED");
        });
    }
    void admitted(Plan p,long actor){
        if(!enabled)throw new IllegalStateException("OFF");
        if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+ORD+" WHERE id=? AND plan_hash=? AND approver=? AND state='APPROVED' AND approved_at>clock_timestamp()-interval '24 hours')",Boolean.class,p.id,digest(p),actor)))
            throw new IllegalStateException("EXECUTION_DENIED");
    }
    Move verifyMove(Move m){
        var rows=db.queryForList("SELECT archive_id,bah,sjh FROM app."+m.family.table+" WHERE id=? FOR UPDATE",m.id);
        if(rows.size()!=1)throw new KnownRollback("SOURCE_NOT_FOUND");
        var row=rows.getFirst();
        if(!Objects.equals(row.get("archive_id"),m.before))throw new KnownRollback("STALE_LINK");
        if(m.after==null){
            if(!Objects.equals(row.get("bah"),m.bah)||!Objects.equals(row.get("sjh"),m.sjh))throw new KnownRollback("DETACH_CHANGES_FACT");
        }else{
            Long resolved=db.queryForObject("SELECT archive_id FROM app.resolve_archive_identity_v1(?,?) WHERE rule_version=1",Long.class,m.bah,m.sjh);
            if(!Objects.equals(resolved,m.after))throw new KnownRollback("IDENTITY_CONFLICT");
        }
        return new Move(m.family,m.id,m.after,m.before,(String)row.get("bah"),(String)row.get("sjh"));
    }
    void apply(Plan p,boolean failAfterFirst){
        tx.executeWithoutResult(t->{long actor=authorized();admitted(p,actor);event(p.id,"INTENT",actor,"ADMITTED");});
        try{
            tx.executeWithoutResult(t->{
                long actor=authorized();admitted(p,actor);locks();
                if(!p.expected.equals(hash(snapshot(true))))throw new KnownRollback("STALE_PLAN");
                if(p.original!=null){
                    String applied=db.queryForObject("SELECT applied_snapshot FROM "+ORD+" WHERE id=? AND state='APPLIED'",String.class,p.original);
                    if(!Objects.equals(applied,p.expected))throw new KnownRollback("COMPENSATION_STALE");
                }
                var inverse=new ArrayList<Move>();
                for(Move m:p.moves){
                    Move old=verifyMove(m);
                    if(p.action==Action.ATTACH&&(!Objects.equals(old.bah,m.bah)||!Objects.equals(old.sjh,m.sjh)))
                        throw new KnownRollback("ATTACH_CHANGES_FACT");
                    inverse.add(old);
                }
                String protectedFacts=factsWithoutIdentity();
                String protectedMasters=masterFacts();
                int n=0;
                for(Move m:p.moves){
                    if(db.update("UPDATE app."+m.family.table+" SET archive_id=?,bah=?,sjh=? WHERE id=? AND archive_id IS NOT DISTINCT FROM ?",m.after,m.bah,m.sjh,m.id,m.before)!=1)
                        throw new KnownRollback("STALE_LINK");
                    var row=db.queryForMap("SELECT archive_id,bah,sjh FROM app."+m.family.table+" WHERE id=?",m.id);
                    if(!Objects.equals(row.get("archive_id"),m.after)||!Objects.equals(row.get("bah"),m.bah)||!Objects.equals(row.get("sjh"),m.sjh))throw new KnownRollback("POSTCONDITION");
                    if(++n==1&&failAfterFirst)throw new KnownRollback("INJECTED");
                }
                if(!protectedFacts.equals(factsWithoutIdentity())||!protectedMasters.equals(masterFacts()))
                    throw new KnownRollback("NON_RELATION_FACT_CHANGED");
                if(db.update("UPDATE "+ORD+" SET state='APPLIED',applied_snapshot=?,inverse_hash=? WHERE id=? AND state='APPROVED'",hash(snapshot(true)),movesDigest(inverse),p.id)!=1)
                    throw new KnownRollback("STATE_CHANGED");
                event(p.id,"OUTCOME",actor,"COMMITTED");
            });
        }catch(KnownRollback|DataIntegrityViolationException ex){
            // Only explicit rollback/constraint failures; uncertain commit is NOT guessed.
            tx.executeWithoutResult(t->{
                long actor=authorized();
                if(db.update("UPDATE "+ORD+" SET state='FAILED' WHERE id=? AND state='APPROVED'",p.id)!=1)throw new IllegalStateException("UNCERTAIN");
                event(p.id,"OUTCOME",actor,"ROLLED_BACK");
            });
            throw ex;
        }
    }
    static final class KnownRollback extends RuntimeException {KnownRollback(String s){super(s);}}
    void ready(Plan p){as(proposer);propose(p);as(approver);approve(p);}
    void execute(Plan p){ready(p);apply(p,false);assertThat(state(p)).isEqualTo("APPLIED");paired(p,"COMMITTED");}
    void paired(Plan p,String outcome){
        assertThat(db.queryForList("SELECT phase||':'||observation FROM "+EVT+" WHERE id=? ORDER BY phase",String.class,p.id))
            .containsExactly("APPROVE:APPROVED","INTENT:ADMITTED","OUTCOME:"+outcome,"PROPOSE:PROPOSED");
        assertThat(db.queryForObject("SELECT count(*) FROM "+EVT+" WHERE id=? AND ((phase='PROPOSE' AND actor=?) OR (phase IN ('APPROVE','INTENT','OUTCOME') AND actor=?))",Long.class,p.id,proposer,approver)).isEqualTo(4L);
    }
    void link(Family f,Long expected){assertThat(db.queryForObject("SELECT archive_id FROM app."+f.table+" WHERE id=?",Long.class,ids.get(f))).isEqualTo(expected);}
    List<Move> all(Long from,Long to,String sjh){return Arrays.stream(Family.values()).map(f->move(f,from,to,sjh)).toList();}
    String masterFacts(){return String.join("\n",db.queryForList("SELECT to_jsonb(a)::text FROM app.mr_archive a ORDER BY id",String.class));}
    String factsWithoutIdentity(){
        var out=new ArrayList<String>();
        for(Family f:Family.values())out.addAll(db.queryForList("SELECT (to_jsonb(s)-'archive_id'-'bah'-'sjh')::text FROM app."+f.table+" s ORDER BY id",String.class));
        return String.join("\n",out);
    }
    @ParameterizedTest @EnumSource(Family.class)
    void attachCorrectDetachAndReassign(Family f){
        enabled=true;String facts=factsWithoutIdentity();
        execute(plan(Action.ATTACH,List.of(move(f,null,a,A))));link(f,a);
        // Explicit synthetic correction of source identity, not an inferred merge.
        execute(plan(Action.CORRECT,List.of(move(f,a,b,B))));link(f,b);
        execute(plan(Action.DETACH,List.of(move(f,b,null,B))));link(f,null);
        execute(plan(Action.ATTACH,List.of(move(f,null,b,B))));link(f,b);
        execute(plan(Action.REASSIGN,List.of(move(f,b,c,C))));link(f,c);
        assertThat(factsWithoutIdentity()).isEqualTo(facts);
        assertThat(count("mr_archive")).isEqualTo(3L);
        for(Family other:Family.values())if(other!=f)link(other,null);
        System.out.println("RELATION "+f+" attach=2 correct=1 detach=1 reassign=1 audit_pairs=5");
    }
    @Test void mergeSplitAndCompensateExplicitMembers(){
        enabled=true;String initial=snapshot(false);String facts=factsWithoutIdentity();
        execute(plan(Action.ATTACH,all(null,a,A)));
        execute(plan(Action.SPLIT_CANDIDATE,List.of(move(Family.SCAN,a,b,B),move(Family.BOX,a,b,B))));
        link(Family.SCAN,b);link(Family.BOX,b);link(Family.STATISTICS,a);link(Family.PATIENT,a);
        String split=snapshot(false);
        Plan merge=plan(Action.MERGE_CANDIDATE,List.of(move(Family.SCAN,b,a,A),move(Family.BOX,b,a,A)));
        execute(merge);for(Family f:Family.values())link(f,a);
        Plan reverse=new Plan(UUID.randomUUID(),Action.COMPENSATE,List.of(move(Family.SCAN,a,b,B),move(Family.BOX,a,b,B)),hash(snapshot(true)),merge.id);
        execute(reverse);assertThat(snapshot(false)).isEqualTo(split);
        assertThat(factsWithoutIdentity()).isEqualTo(facts);assertThat(count("mr_archive")).isEqualTo(3L);
        assertThat(snapshot(false)).isNotEqualTo(initial);
        System.out.println("RELATION_GROUP split=2 merge=2 compensate=2 preserved_master=3 audit_pairs=4");
    }
    @Test void approvalDefaultOffAndReplay(){
        Plan p=plan(Action.ATTACH,all(null,a,A));String before=snapshot(false);as(proposer);
        assertThatThrownBy(()->propose(p)).hasMessage("OFF");enabled=true;
        as(nurse);assertThatThrownBy(()->propose(p)).isInstanceOf(BusinessException.class);
        as(proposer);propose(p);assertThatThrownBy(()->approve(p)).hasMessage("APPROVAL_DENIED");
        assertThatThrownBy(()->apply(p,false)).hasMessage("EXECUTION_DENIED");
        as(approver);approve(p);as(third);assertThatThrownBy(()->apply(p,false)).hasMessage("EXECUTION_DENIED");
        assertThat(snapshot(false)).isEqualTo(before);as(approver);apply(p,false);paired(p,"COMMITTED");
        String after=snapshot(false);assertThatThrownBy(()->apply(p,false)).hasMessage("EXECUTION_DENIED");
        assertThat(snapshot(false)).isEqualTo(after);
    }
    @Test void staleAbaAndExpiredApproval(){
        enabled=true;Plan p=plan(Action.ATTACH,all(null,a,A));ready(p);
        db.update("UPDATE app.mr_scan SET pages=8 WHERE id=?",ids.get(Family.SCAN));
        db.update("UPDATE app.mr_scan SET pages=7 WHERE id=?",ids.get(Family.SCAN));
        String before=snapshot(false);assertThatThrownBy(()->apply(p,false)).hasMessage("STALE_PLAN");
        assertThat(snapshot(false)).isEqualTo(before);paired(p,"ROLLED_BACK");
        Plan q=plan(Action.ATTACH,all(null,a,A));ready(q);
        db.update("UPDATE "+ORD+" SET approved_at=clock_timestamp()-interval '25 hours' WHERE id=?",q.id);
        assertThatThrownBy(()->apply(q,false)).hasMessage("EXECUTION_DENIED");assertThat(snapshot(false)).isEqualTo(before);
    }
    @Test void partialWriteAndAuditFailureRollBack(){
        enabled=true;String before=snapshot(false);
        Plan p=plan(Action.ATTACH,all(null,a,A));ready(p);
        assertThatThrownBy(()->apply(p,true)).hasMessage("INJECTED");assertThat(snapshot(false)).isEqualTo(before);paired(p,"ROLLED_BACK");
        Plan q=plan(Action.ATTACH,all(null,a,A));ready(q);
        db.execute("ALTER TABLE "+EVT+" ADD CONSTRAINT reject_commit CHECK(observation<>'COMMITTED')");
        try{assertThatThrownBy(()->apply(q,false)).isInstanceOf(DataIntegrityViolationException.class);}
        finally{db.execute("ALTER TABLE "+EVT+" DROP CONSTRAINT reject_commit");}
        assertThat(snapshot(false)).isEqualTo(before);paired(q,"ROLLED_BACK");
        assertThat(state(p)).isEqualTo("FAILED");assertThat(state(q)).isEqualTo("FAILED");
    }
    @Test void correctWrongForeignKeyWithoutChangingRawFacts(){
        enabled=true;
        db.update("UPDATE app.mr_scan SET archive_id=? WHERE id=?",b,ids.get(Family.SCAN));
        String facts=factsWithoutIdentity();
        execute(plan(Action.CORRECT,List.of(move(Family.SCAN,b,a,A))));
        link(Family.SCAN,a);
        assertThat(db.queryForObject("SELECT sjh FROM app.mr_scan WHERE id=?",String.class,ids.get(Family.SCAN))).isEqualTo(A);
        assertThat(factsWithoutIdentity()).isEqualTo(facts);
        for(Family other:Family.values())if(other!=Family.SCAN)link(other,null);
    }
    @Test void invalidGroupAndChangedCompensationAreRejected(){
        enabled=true;execute(plan(Action.ATTACH,all(null,a,A)));
        String before=snapshot(false);as(proposer);
        var incomplete=plan(Action.MERGE_CANDIDATE,List.of(move(Family.SCAN,a,b,B),move(Family.BOX,a,b,B)));
        assertThatThrownBy(()->propose(incomplete)).hasMessage("MEMBERSHIP_SCOPE");
        assertThatThrownBy(()->propose(plan(Action.SPLIT_CANDIDATE,all(a,b,B)))).hasMessage("MEMBERSHIP_SCOPE");
        assertThatThrownBy(()->propose(plan(Action.ATTACH,List.of(move(Family.SCAN,a,b,B))))).hasMessage("INVALID_TRANSITION");
        assertThat(snapshot(false)).isEqualTo(before);
        Plan split=plan(Action.SPLIT_CANDIDATE,List.of(move(Family.SCAN,a,b,B),move(Family.BOX,a,b,B)));
        execute(split);String after=snapshot(false);as(proposer);
        var altered=new Plan(UUID.randomUUID(),Action.COMPENSATE,List.of(move(Family.SCAN,b,c,C),move(Family.BOX,b,c,C)),hash(snapshot(true)),split.id);
        assertThatThrownBy(()->propose(altered)).hasMessage("COMPENSATION_STALE_OR_CHANGED");
        assertThat(snapshot(false)).isEqualTo(after);
        db.update("UPDATE app.mr_scan SET pages=9 WHERE id=?",ids.get(Family.SCAN));
        var stale=new Plan(UUID.randomUUID(),Action.COMPENSATE,List.of(move(Family.SCAN,b,a,A),move(Family.BOX,b,a,A)),hash(snapshot(true)),split.id);
        assertThatThrownBy(()->propose(stale)).hasMessage("COMPENSATION_STALE_OR_CHANGED");
        link(Family.SCAN,b);link(Family.BOX,b);
    }
    @Test void wrongTargetAndChangedDetachFactFailClosed(){
        enabled=true;String before=snapshot(false);
        Plan p=plan(Action.ATTACH,List.of(move(Family.SCAN,null,b,A)));ready(p);
        assertThatThrownBy(()->apply(p,false)).hasMessage("IDENTITY_CONFLICT");
        paired(p,"ROLLED_BACK");assertThat(snapshot(false)).isEqualTo(before);
        execute(plan(Action.ATTACH,List.of(move(Family.SCAN,null,a,A))));
        before=snapshot(false);
        Plan q=plan(Action.DETACH,List.of(move(Family.SCAN,a,null,B)));ready(q);
        assertThatThrownBy(()->apply(q,false)).hasMessage("DETACH_CHANGES_FACT");
        paired(q,"ROLLED_BACK");assertThat(snapshot(false)).isEqualTo(before);
    }
    @Test void revokedApproverAndIntentFailureBlockBeforeBusiness(){
        enabled=true;String before=snapshot(false);
        Plan p=plan(Action.ATTACH,all(null,a,A));ready(p);
        db.update("UPDATE app.mr_auth_user SET role_code='NURSE' WHERE id=?",approver);
        assertThatThrownBy(()->apply(p,false)).isInstanceOf(BusinessException.class);
        assertThat(snapshot(false)).isEqualTo(before);
        assertThat(db.queryForObject("SELECT count(*) FROM "+EVT+" WHERE id=?",Long.class,p.id)).isEqualTo(2L);
        db.update("UPDATE app.mr_auth_user SET role_code='ADMIN' WHERE id=?",approver);
        db.execute("ALTER TABLE "+EVT+" ADD CONSTRAINT reject_intent CHECK(phase<>'INTENT')");
        try{assertThatThrownBy(()->apply(p,false)).isInstanceOf(DataIntegrityViolationException.class);}
        finally{db.execute("ALTER TABLE "+EVT+" DROP CONSTRAINT reject_intent");}
        assertThat(snapshot(false)).isEqualTo(before);
        assertThat(db.queryForObject("SELECT count(*) FROM "+EVT+" WHERE id=?",Long.class,p.id)).isEqualTo(2L);
        apply(p,false);paired(p,"COMMITTED");
    }
    @Test void groupRollbackAndRealReadAfterCommittedMoves(){
        enabled=true;
        execute(plan(Action.ATTACH,all(null,a,A)));
        assertThat(reader.observe(a).images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(reader.observe(a).patient().sourceId()).isEqualTo(Long.toString(ids.get(Family.PATIENT)));
        String before=snapshot(false);
        var group=List.of(move(Family.SCAN,a,b,B),move(Family.BOX,a,b,B));
        Plan failed=plan(Action.SPLIT_CANDIDATE,group);ready(failed);
        assertThatThrownBy(()->apply(failed,true)).hasMessage("INJECTED");paired(failed,"ROLLED_BACK");
        assertThat(snapshot(false)).isEqualTo(before);
        assertThat(reader.observe(a).images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(reader.observe(b).images().activeLinkedRowCount()).isZero();
        execute(plan(Action.SPLIT_CANDIDATE,group));
        var old=reader.observe(a);var fresh=reader.observe(b);
        assertThat(old.images().activeLinkedRowCount()).isZero();
        assertThat(fresh.images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(old.physicalLocation().linkedCountLowerBound()).isZero();
        assertThat(fresh.physicalLocation().linkedCountLowerBound()).isEqualTo(1);
        assertThat(old.patient().sourceId()).isEqualTo(Long.toString(ids.get(Family.PATIENT)));
        assertThat(fresh.patient().sourceId()).isNull();
        execute(plan(Action.MERGE_CANDIDATE,List.of(move(Family.SCAN,b,a,A),move(Family.BOX,b,a,A))));
        assertThat(snapshot(false)).isEqualTo(before);
        assertThat(reader.observe(a).images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(reader.observe(b).images().activeLinkedRowCount()).isZero();
        System.out.println("RELATION_READ split_rollback=1 old_new_scan_box=4 patient_binding=2 merge_restore=1");
    }
    @Test void realPatientUniqueConstraintRollsBackGroup(){
        enabled=true;source(Family.PATIENT,A,a);String before=snapshot(false);
        Plan p=plan(Action.ATTACH,all(null,a,A));ready(p);
        assertThatThrownBy(()->apply(p,false)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot(false)).isEqualTo(before);paired(p,"ROLLED_BACK");
    }
}
