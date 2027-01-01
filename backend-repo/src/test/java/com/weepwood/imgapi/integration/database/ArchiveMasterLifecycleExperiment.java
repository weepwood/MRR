package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.repository.ArchiveManifestRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Test-only master lifecycle and consumer-version protocol, not a production adapter. */
@org.springframework.test.context.TestPropertySource(properties="mybatis.configuration.map-underscore-to-camel-case=true")
@org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
class ArchiveMasterLifecycleExperiment extends ArchiveRelationLifecycleExperiment {
    static final String M="app.mrr_test_master_state", H="app.mrr_test_master_history",
        P="app.mrr_test_master_plan", E="app.mrr_test_master_event", T="app.mrr_test_ld_token";
    static final String NEW="7460010";
    @Autowired ScanMapper scanMapper;
    @Autowired com.weepwood.imgapi.mapper.ExternalArchiveAccessMapper externalMapper;
    @Autowired com.weepwood.imgapi.mapper.ImageContentMapper contentMapper;
    boolean masterGuarded,masterEnabled;
    record MasterPlan(UUID id,String kind,long from,Long target,String newCode,List<Move> members,String evidence){}
    enum LD {
        LD01("TICKET_REUSE"),LD02("EXCHANGE_OR_STREAM"),LD03("EXPORT_PREPARE"),
        LD04("EXPORT_PUBLISH"),LD05("SUCCESS_DOWNLOAD"),LD06("MANIFEST_CURRENT"),
        LD07("OCR_PUBLISH"),LD08("CLASSIFICATION_APPLY"),LD09("OSS_PUBLISH"),
        LD10("CACHE_REOPEN"),LD11("APPROVED_EVIDENCE"),LD12("RETENTION_RESTORE");
        final String stage;LD(String stage){this.stage=stage;}
    }
    @BeforeEach void setupMaster(){
        assertThat(Boolean.getBoolean("mrr.test.master.lifecycle.synthetic")).isTrue();
        masterGuarded=true;
        db.execute("""
            CREATE TABLE app.mrr_test_master_state(
                id bigint PRIMARY KEY REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
                generation bigint NOT NULL DEFAULT 0 CHECK(generation>=0),
                status text NOT NULL CHECK(status IN ('ACTIVE','RETIRED')),
                successor bigint REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
                CHECK((status='ACTIVE' AND successor IS NULL) OR
                      (status='RETIRED' AND successor IS NOT NULL AND successor<>id)));
            CREATE TABLE app.mrr_test_master_plan(
                id uuid PRIMARY KEY, digest text NOT NULL, proposer bigint NOT NULL,
                approver bigint, approved_at timestamptz, status text NOT NULL,
                CHECK(approver IS NULL OR proposer<>approver));
            CREATE TABLE app.mrr_test_master_event(
                id uuid REFERENCES app.mrr_test_master_plan, phase text, actor bigint NOT NULL,
                observation text NOT NULL, PRIMARY KEY(id,phase));
            CREATE TABLE app.mrr_test_master_history(
                operation uuid REFERENCES app.mrr_test_master_plan,
                master_id bigint REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
                before_fact text NOT NULL, after_fact text NOT NULL,
                PRIMARY KEY(operation,master_id));
            CREATE TABLE app.mrr_test_ld_token(
                id uuid PRIMARY KEY, master_id bigint REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
                generation bigint NOT NULL, scope_hash text NOT NULL,
                stage text NOT NULL, state text NOT NULL CHECK(state IN ('ISSUED','OPEN','DONE','CANCELLED')),
                artifact text NOT NULL);
            """);
        db.update("INSERT INTO "+M+"(id,status) SELECT id,'ACTIVE' FROM app.mr_archive");
    }
    @AfterEach void cleanupMaster(){
        if(masterGuarded)db.execute("DROP TABLE IF EXISTS "+T+","+H+","+E+","+P+","+M);
    }
    String masterEvidence(){
        return hash(snapshot(true)+db.queryForList("SELECT to_jsonb(s)::text FROM "+M+" s ORDER BY id",String.class));
    }
    String status(long id){return db.queryForObject("SELECT status FROM "+M+" WHERE id=?",String.class,id);}
    long generation(long id){return db.queryForObject("SELECT generation FROM "+M+" WHERE id=?",Long.class,id);}
    String scopeHash(long id){
        var facts=new ArrayList<String>();
        facts.add(db.queryForObject("SELECT jsonb_build_array(to_jsonb(a),a.xmin::text)::text FROM app.mr_archive a WHERE id=?",String.class,id));
        for(Family f:Family.values())facts.addAll(db.queryForList("SELECT jsonb_build_array(?,to_jsonb(s),s.xmin::text)::text FROM app."+f.table+" s WHERE archive_id=? ORDER BY id",String.class,f.name(),id));
        return hash(facts.toString());
    }
    void initialize(){enabled=true;execute(plan(Action.ATTACH,all(null,a,A)));masterEnabled=true;}
    MasterPlan merge(){
        return new MasterPlan(UUID.randomUUID(),"MERGE",a,b,B,all(a,b,B),masterEvidence());
    }
    MasterPlan split(){
        return new MasterPlan(UUID.randomUUID(),"SPLIT",a,null,NEW,
            List.of(move(Family.SCAN,a,null,NEW),move(Family.BOX,a,null,NEW)),masterEvidence());
    }
    String masterDigest(MasterPlan p){
        return hash(p.id+"|"+p.kind+"|"+p.from+"|"+p.target+"|"+p.newCode+"|"+movesDigest(p.members)+"|"+p.evidence);
    }
    void masterEvent(MasterPlan p,String phase,long actor,String result){db.update("INSERT INTO "+E+" VALUES (?,?,?,?)",p.id,phase,actor,result);}
    void proposeMaster(MasterPlan p){
        if(!masterEnabled)throw new IllegalStateException("OFF");
        tx.executeWithoutResult(t->{
            long actor=authorized();locks();
            if(!masterEvidence().equals(p.evidence))throw new IllegalStateException("STALE_MASTER");
            db.update("INSERT INTO "+P+"(id,digest,proposer,status) VALUES (?,?,?,'PROPOSED')",p.id,masterDigest(p),actor);
            masterEvent(p,"PROPOSE",actor,"PROPOSED");
        });
    }
    void approveMaster(MasterPlan p){
        tx.executeWithoutResult(t->{
            long actor=authorized();locks();
            if(!masterEvidence().equals(p.evidence))throw new IllegalStateException("STALE_MASTER");
            if(db.update("UPDATE "+P+" SET status='APPROVED',approver=?,approved_at=clock_timestamp() WHERE id=? AND digest=? AND proposer<>? AND status='PROPOSED'",actor,p.id,masterDigest(p),actor)!=1)
                throw new IllegalStateException("APPROVAL_DENIED");
            masterEvent(p,"APPROVE",actor,"APPROVED");
        });
    }
    void readyMaster(MasterPlan p){as(proposer);proposeMaster(p);as(approver);approveMaster(p);}
    void admittedMaster(MasterPlan p,long actor){
        if(!masterEnabled||!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+P+" WHERE id=? AND digest=? AND approver=? AND status='APPROVED' AND approved_at>clock_timestamp()-interval '24 hours')",Boolean.class,p.id,masterDigest(p),actor)))
            throw new IllegalStateException("EXECUTION_DENIED");
    }
    long applyMaster(MasterPlan p,boolean fail){return applyMaster(p,fail,()->{});}
    long applyMaster(MasterPlan p,boolean fail,Runnable afterLock){
        tx.executeWithoutResult(t->{long actor=authorized();admittedMaster(p,actor);masterEvent(p,"INTENT",actor,"ADMITTED");});
        try{
            return tx.execute(t->{
                long actor=authorized();admittedMaster(p,actor);locks();
                afterLock.run();
                if(!masterEvidence().equals(p.evidence))throw new KnownRollback("STALE_MASTER");
                if(!status(p.from).equals("ACTIVE"))throw new KnownRollback("RETIRED");
                if(p.members.isEmpty()||p.members.size()>16||p.members.stream().map(m->m.family()+":"+m.id()).distinct().count()!=p.members.size())
                    throw new KnownRollback("MEMBERSHIP");
                long members=0;for(Family f:Family.values())members+=db.queryForObject("SELECT count(*) FROM app."+f.table+" WHERE archive_id=?",Long.class,p.from);
                boolean merge=p.kind.equals("MERGE");
                if(merge?members!=p.members.size():!p.kind.equals("SPLIT")||members<=p.members.size())throw new KnownRollback("MEMBERSHIP");
                if(p.members.stream().anyMatch(m->!Objects.equals(m.before(),p.from)||!Objects.equals(m.after(),p.target)||!BAH.equals(m.bah())||!p.newCode.equals(m.sjh())))throw new KnownRollback("PLAN_SCOPE");
                if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+T+" WHERE master_id IN (?,?) AND state='OPEN')",Boolean.class,p.from,p.target)))
                    throw new KnownRollback("IN_FLIGHT");
                String oldSource=scopeHash(p.from),oldTarget=merge?scopeHash(p.target):"ABSENT";
                long target;
                if(merge){
                    if(p.target==null||p.target==p.from||!status(p.target).equals("ACTIVE"))throw new KnownRollback("TARGET");
                    target=p.target;
                }else{
                    if(p.target!=null||!"NO_MATCH".equals(db.queryForObject("SELECT resolution_state FROM app.resolve_archive_identity_v1(?,?)",String.class,BAH,p.newCode)))throw new KnownRollback("TARGET_EXISTS");
                    target=master(p.newCode);
                    db.update("INSERT INTO "+M+"(id,status) VALUES (?,'ACTIVE')",target);
                }
                String facts=factsWithoutIdentity();
                var actual=new ArrayList<Move>();
                for(Move m:p.members){
                    var moved=new Move(m.family(),m.id(),m.before(),target,m.bah(),m.sjh());
                    verifyMove(moved);actual.add(moved);
                }
                int n=0;
                for(Move m:actual){
                    if(db.update("UPDATE app."+m.family().table+" SET archive_id=?,bah=?,sjh=? WHERE id=? AND archive_id=?",target,m.bah(),m.sjh(),m.id(),p.from)!=1)
                        throw new KnownRollback("STALE_MEMBER");
                    assertThat(db.queryForObject("SELECT archive_id FROM app."+m.family().table+" WHERE id=?",Long.class,m.id())).isEqualTo(target);
                    if(++n==1&&fail)throw new KnownRollback("INJECTED");
                }
                if(!factsWithoutIdentity().equals(facts))throw new KnownRollback("FACT_CHANGED");
                if(merge)db.update("UPDATE "+M+" SET status='RETIRED',successor=?,generation=generation+1 WHERE id=?",target,p.from);
                else db.update("UPDATE "+M+" SET generation=generation+1 WHERE id=?",p.from);
                db.update("UPDATE "+M+" SET generation=generation+1 WHERE id=?",target);
                db.update("INSERT INTO "+H+" VALUES (?,?,?,?),(?,?,?,?)",p.id,p.from,oldSource,scopeHash(p.from),p.id,target,oldTarget,scopeHash(target));
                db.update("UPDATE "+P+" SET status='APPLIED' WHERE id=?",p.id);
                masterEvent(p,"OUTCOME",actor,"COMMITTED");return target;
            });
        }catch(KnownRollback|DataIntegrityViolationException ex){
            tx.executeWithoutResult(t->{long actor=authorized();db.update("UPDATE "+P+" SET status='FAILED' WHERE id=? AND status='APPROVED'",p.id);masterEvent(p,"OUTCOME",actor,"ROLLED_BACK");});
            throw ex;
        }
    }
    void masterPaired(MasterPlan p,String result){
        assertThat(db.queryForList("SELECT phase||':'||observation FROM "+E+" WHERE id=? ORDER BY phase",String.class,p.id))
            .containsExactly("APPROVE:APPROVED","INTENT:ADMITTED","OUTCOME:"+result,"PROPOSE:PROPOSED");
        assertThat(db.queryForObject("SELECT count(*) FROM "+E+" WHERE id=? AND ((phase='PROPOSE' AND actor=?) OR (phase<>'PROPOSE' AND actor=?))",Long.class,p.id,proposer,approver)).isEqualTo(4L);
    }
    long runMaster(MasterPlan p){readyMaster(p);long target=applyMaster(p,false);masterPaired(p,"COMMITTED");return target;}
    UUID issue(long id,LD ld){
        return tx.execute(t->{authorized();locks();
            if(!status(id).equals("ACTIVE"))throw new IllegalStateException("RETIRED");
            UUID token=UUID.randomUUID();
            db.update("INSERT INTO "+T+" VALUES (?,?,?,? ,?,'ISSUED',?)",token,id,generation(id),scopeHash(id),ld.stage,"synthetic-artifact-"+ld.name());
            return token;
        });
    }
    boolean use(UUID token,LD stage,String next){
        return tx.execute(t->{authorized();locks();
            var row=db.queryForMap("SELECT * FROM "+T+" WHERE id=? FOR UPDATE",token);
            long id=(Long)row.get("master_id");
            if(!stage.stage.equals(row.get("stage"))||!"ISSUED".equals(row.get("state"))||!status(id).equals("ACTIVE")||
                generation(id)!=(Long)row.get("generation")||!scopeHash(id).equals(row.get("scope_hash")))return false;
            return db.update("UPDATE "+T+" SET state=? WHERE id=? AND state='ISSUED'",next,token)==1;
        });
    }
    @Test void masterMergeRetainsStableIdAndRetiresOldIdentity(){
        initialize();String facts=factsWithoutIdentity();String oldMaster=masterFacts();
        MasterPlan p=merge();runMaster(p);
        assertThat(status(a)).isEqualTo("RETIRED");assertThat(status(b)).isEqualTo("ACTIVE");
        assertThat(db.queryForObject("SELECT successor FROM "+M+" WHERE id=?",Long.class,a)).isEqualTo(b);
        assertThat(masterFacts()).isEqualTo(oldMaster);assertThat(factsWithoutIdentity()).isEqualTo(facts);
        for(Family f:Family.values())link(f,b);
        assertThat(count("mr_archive")).isEqualTo(3L);
        assertThat(db.queryForObject("SELECT archive_id FROM app.resolve_archive_identity_v1(?,?)",Long.class,BAH,A)).isEqualTo(a);
        assertThatThrownBy(()->issue(a,LD.LD01)).hasMessage("RETIRED");
        assertThat(reader.observe(b).images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(db.queryForObject("SELECT count(*) FROM "+H+" WHERE operation=?",Long.class,p.id)).isEqualTo(2L);
        System.out.println("MASTER_MERGE members=4 retained_ids=3 retired=1 history=2");
    }
    @Test void masterSplitCreatesNewIdAndRollbackRestoresAll(){
        initialize();String before=masterEvidence();String facts=factsWithoutIdentity();
        MasterPlan bad=split();readyMaster(bad);
        assertThatThrownBy(()->applyMaster(bad,true)).hasMessage("INJECTED");
        masterPaired(bad,"ROLLED_BACK");assertThat(masterEvidence()).isEqualTo(before);
        assertThat(count("mr_archive")).isEqualTo(3L);
        MasterPlan p=split();long target=runMaster(p);
        assertThat(target).isNotIn(a,b,c);assertThat(count("mr_archive")).isEqualTo(4L);
        link(Family.SCAN,target);link(Family.BOX,target);link(Family.STATISTICS,a);link(Family.PATIENT,a);
        assertThat(status(a)).isEqualTo("ACTIVE");assertThat(status(target)).isEqualTo("ACTIVE");
        assertThat(factsWithoutIdentity()).isEqualTo(facts);
        assertThat(reader.observe(a).images().activeLinkedRowCount()).isZero();
        assertThat(reader.observe(target).images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(db.queryForObject("SELECT count(*) FROM "+H+" WHERE operation=?",Long.class,p.id)).isEqualTo(2L);
        System.out.println("MASTER_SPLIT new_master=1 moved=2 retained=2 rollback=1 history=2");
    }
    @Test void masterApprovalAndPatientCollisionRollBack(){
        initialize();source(Family.PATIENT,B,b);String before=masterEvidence();
        MasterPlan p=merge();as(proposer);proposeMaster(p);
        assertThatThrownBy(()->approveMaster(p)).hasMessage("APPROVAL_DENIED");
        as(approver);approveMaster(p);as(third);
        assertThatThrownBy(()->applyMaster(p,false)).hasMessage("EXECUTION_DENIED");
        as(approver);assertThatThrownBy(()->applyMaster(p,false)).isInstanceOf(DataIntegrityViolationException.class);
        masterPaired(p,"ROLLED_BACK");assertThat(masterEvidence()).isEqualTo(before);
        assertThat(db.queryForObject("SELECT count(*) FROM "+H,Long.class)).isZero();
    }
    @ParameterizedTest @EnumSource(LD.class)
    void ldVersionProtocolRejectsBothAffectedSidesAndPreservesHistory(LD ld){
        initialize();UUID old=issue(a,ld),target=issue(b,ld),unaffected=issue(c,ld);
        var before=db.queryForList("SELECT artifact FROM "+T+" ORDER BY id",String.class);
        runMaster(merge());
        assertThat(use(old,ld,"DONE")).isFalse();assertThat(use(target,ld,"DONE")).isFalse();
        assertThat(use(unaffected,ld,"DONE")).isTrue();
        assertThat(db.queryForList("SELECT artifact FROM "+T+" ORDER BY id",String.class)).isEqualTo(before);
        assertThat(use(issue(b,ld),ld,"DONE")).isTrue();
        assertThatThrownBy(()->issue(a,ld)).hasMessage("RETIRED");
        System.out.println(ld.name()+" CANDIDATE stale_denied=2 unaffected=1 fresh=1 retired_issue_denied=1");
    }
    @Test void ld02OpenLeaseBlocksMutationUntilDrained(){
        initialize();UUID lease=issue(a,LD.LD02);
        assertThat(use(lease,LD.LD02,"OPEN")).isTrue();
        MasterPlan p=merge();readyMaster(p);String before=masterEvidence();
        assertThatThrownBy(()->applyMaster(p,false)).hasMessage("IN_FLIGHT");
        masterPaired(p,"ROLLED_BACK");assertThat(masterEvidence()).isEqualTo(before);
        db.update("UPDATE "+T+" SET state='DONE' WHERE id=? AND state='OPEN'",lease);
        runMaster(merge());assertThat(use(lease,LD.LD02,"OPEN")).isFalse();
    }
    @Test void ld10RawSqlChangesInvalidateSnapshotEvenWithoutGenerationChange(){
        initialize();UUID token=issue(a,LD.LD10);long version=generation(a);
        db.update("UPDATE app.mr_scan SET pages=pages+1 WHERE id=?",ids.get(Family.SCAN));
        assertThat(generation(a)).isEqualTo(version);assertThat(use(token,LD.LD10,"DONE")).isFalse();
        assertThat(use(issue(a,LD.LD10),LD.LD10,"DONE")).isTrue();
    }
    @Test void ld12RetiredMasterAndHistoryCannotBePhysicallyDeleted(){
        initialize();MasterPlan p=merge();runMaster(p);String before=masterEvidence();
        for(long id:List.of(a,b)){
            assertThatThrownBy(()->db.update("DELETE FROM app.mr_archive WHERE id=?",id)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(masterEvidence()).isEqualTo(before);
        }
        for(Family f:Family.values())link(f,b);
        assertThat(db.queryForObject("SELECT count(*) FROM "+H+" WHERE operation=?",Long.class,p.id)).isEqualTo(2L);
    }
    @Test void ld01And02StaleScopesAreRejectedWithRealLocalBytes(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root)throws Exception{
        initialize();int moved=Math.toIntExact(ids.get(Family.SCAN));
        int existing=Math.toIntExact(source(Family.SCAN,B,b));
        java.nio.file.Files.write(root.resolve("moved.png"),new byte[]{1,2,3});
        java.nio.file.Files.write(root.resolve("existing.png"),new byte[]{8,9});
        db.update("UPDATE app.mr_scan SET filename='moved.png',folder='synthetic',source_type='LOCAL',source_ref='moved.png' WHERE id=?",moved);
        db.update("UPDATE app.mr_scan SET filename='existing.png',folder='synthetic',source_type='LOCAL',source_ref='existing.png' WHERE id=?",existing);
        var properties=new com.weepwood.imgapi.config.ImageProperties();properties.setBasePath(root.toString());
        var images=new com.weepwood.imgapi.service.impl.ImageContentServiceImpl(contentMapper,new com.weepwood.imgapi.storage.LocalImageStorage(properties));
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        String client="synthetic-master-ld-"+UUID.randomUUID(),session=UUID.randomUUID().toString(),ticket=UUID.randomUUID().toString();
        var scans=new com.weepwood.imgapi.service.impl.ScanServiceImpl(scanMapper,
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.ImageTypeService.class),access,
                org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
        var ext=new com.weepwood.imgapi.service.ExternalArchiveAccessService(
                com.weepwood.imgapi.integration.ExternalScopeFixture.enabled(client),scans,externalMapper,json,
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.ArchiveHistoryService.class));
        var revision=scans.archiveExportRevision(BAH,B,List.of(),1);
        assertThat(revision).matches("[0-9a-f]{64}");
        var cases=json.writeValueAsString(Map.of("version",4,
                "cases",List.of(new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO(BAH,B,null,null,null)),
                "sources",List.of(Map.of("key",BAH+":"+B,"count",1,"revision",revision))));
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("requestId","synthetic-master-ld-"+UUID.randomUUID());
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
        try{
            assertThat(externalMapper.insertSession(hash(session),client,"synthetic",false,cases,java.time.LocalDateTime.now().plusMinutes(2),"127.0.0.1")).isEqualTo(1);
            assertThat(externalMapper.insertTicket(hash(ticket),client,"synthetic",false,cases,java.time.LocalDateTime.now().plusMinutes(2),"127.0.0.1")).isEqualTo(1);
            var old=ext.requireSession(session);
            assertThatThrownBy(()->images.openExternal(moved,old)).isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(403));
            try(var opened=images.openExternal(existing,old).content()){
                // Legacy stream is not integrated with the candidate drain protocol.
                runMaster(merge());
                assertThat(opened.inputStream().readAllBytes()).containsExactly((byte)8,(byte)9);
            }
            assertThatThrownBy(()->ext.requireSession(session))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
            assertThatThrownBy(()->ext.requireDelivery(ext.deliveryReference(session),old))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
            assertThatThrownBy(()->tx.execute(t->ext.consumeTicket(ticket,"127.0.0.1")))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client)).isOne();
            assertThat(db.queryForObject("SELECT used_at IS NULL FROM app.mr_external_archive_ticket WHERE ticket_hash=?",Boolean.class,hash(ticket))).isTrue();
            System.out.println("LD01_LD02 DENIED old_session_new_member=0 old_ticket_exchange=0 old_delivery=0 raw_handle_not_drained=1");
        }finally{
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            db.update("DELETE FROM app.mr_external_archive_access_log WHERE client_id=?",client);
            db.update("DELETE FROM app.mr_external_archive_session WHERE client_id=?",client);
            db.update("DELETE FROM app.mr_external_archive_ticket WHERE client_id=?",client);
        }
    }
    @Test void splitInvalidatesParentAndNeverReusesParentAuthorization(){
        initialize();UUID old=issue(a,LD.LD01),unaffected=issue(c,LD.LD01);
        long target=runMaster(split());
        assertThat(use(old,LD.LD01,"DONE")).isFalse();
        assertThat(use(unaffected,LD.LD01,"DONE")).isTrue();
        assertThat(use(issue(target,LD.LD01),LD.LD01,"DONE")).isTrue();
        assertThat(use(issue(a,LD.LD01),LD.LD01,"DONE")).isTrue();
    }
    @Test void ld06RealManifestMarksMovedMemberStale(){
        initialize();var repo=new ArchiveManifestRepository(db);long job=repo.create(a,approver).orElseThrow();
        try{
            var lease=repo.claim(UUID.randomUUID()).orElseThrow();var row=repo.next(lease).orElseThrow();
            runMaster(merge());
            assertThat(repo.advance(lease,row,"VERIFIED",12,"a".repeat(64))).isTrue();
            assertThat(repo.get(job).orElseThrow().verified()).isZero();
            assertThat(repo.anomalies(job,0)).extracting(ArchiveManifestRepository.Anomaly::status).containsExactly("STALE_SCAN");
            System.out.println("LD06 REAL_MANIFEST stale_scan=1 verified=0");
        }finally{db.update("DELETE FROM app.mrr_archive_manifest WHERE id=?",job);}
    }
    @Test void ld09RealOssClaimRejectsMovedMember(){
        initialize();int id=Math.toIntExact(ids.get(Family.SCAN));
        db.update("UPDATE app.mr_scan SET folder='synthetic',source_type='LOCAL',source_ref='synthetic.png' WHERE id=?",id);
        var prior=scanMapper.findById(id);
        assertThat(prior.getArchiveId()).isEqualTo(a);
        assertThat(prior.getSourceType()).isEqualTo("LOCAL");
        assertThat(prior.getSourceRef()).isEqualTo("synthetic.png");
        assertThat(scanMapper.markMigrationStarted(prior,"synthetic-ld09")).isEqualTo(1);
        runMaster(merge());
        assertThat(scanMapper.completeClaimedMigration(prior,1,"synthetic-ld09","old-key",3L,"md5")).isZero();
        assertThat(scanMapper.findById(id).getOssUrl()).isNull();
        System.out.println("LD09 REAL_OSS stale_cas=1 false_publish=0");
    }
}
