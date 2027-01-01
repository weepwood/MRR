package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.mapper.*;
import com.weepwood.imgapi.ocr.OcrModels.*;
import com.weepwood.imgapi.repository.ArchiveManifestRepository;
import com.weepwood.imgapi.config.GenerationAwareScanCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Synthetic-only consumer boundary probes; not registered as production services. */
@org.springframework.test.context.TestPropertySource(properties={"mybatis.configuration.map-underscore-to-camel-case=true","mybatis.mapper-locations=classpath*:mapper/*.xml"})
@org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
class ArchiveConsumerFenceExperiment extends ArchiveMasterLifecycleExperiment {
    @Autowired OcrMapper ocr;
    @Autowired ClassificationMapper classification;
    boolean consumerEnabled;
    @BeforeEach void guardConsumer(){
        assertThat(masterGuarded && Boolean.getBoolean("mrr.test.consumer.fence.synthetic")).isTrue();
    }
    int scan(){return Math.toIntExact(ids.get(Family.SCAN));}
    void start(){initialize();as(approver);consumerEnabled=true;}
    // Validate and perform the actual DB callback in one transaction, not a check-then-act.
    boolean publish(UUID id,LD stage,Runnable action){
        if(!consumerEnabled)throw new IllegalStateException("OFF");
        return tx.execute(t->{
            authorized();locks();
            var row=db.queryForMap("SELECT * FROM "+T+" WHERE id=? FOR UPDATE",id);
            long master=(Long)row.get("master_id");
            if(!stage.stage.equals(row.get("stage"))||!"ISSUED".equals(row.get("state"))||
                !"ACTIVE".equals(status(master))||generation(master)!=(Long)row.get("generation")||
                !scopeHash(master).equals(row.get("scope_hash")))return false;
            action.run();
            assertThat(db.update("UPDATE "+T+" SET state='DONE' WHERE id=? AND state='ISSUED'",id)).isEqualTo(1);
            return true;
        });
    }
    @Test void ld06HistoryIsNotCurrentAfterIdentityOnlyChange(){
        start();var repo=new ArchiveManifestRepository(db);
        long job=tx.execute(t->repo.create(a,approver).orElseThrow());
        try{
            var lease=tx.execute(t->repo.claim(UUID.randomUUID()).orElseThrow());
            var member=repo.next(lease).orElseThrow();
            assertThat(tx.<Boolean>execute(t->repo.advance(lease,member,"VERIFIED",3,"a".repeat(64)))).isTrue();
            var end=tx.execute(t->repo.claim(UUID.randomUUID()).orElseThrow());
            assertThat(tx.<Boolean>execute(t->repo.finish(end,"COMPLETED"))).isTrue();
            var historical=repo.get(job).orElseThrow();assertThat(historical.verified()).isEqualTo(1);
            UUID token=issue(a,LD.LD06);
            // Source row unchanged; change only master tuple revision.
            db.update("UPDATE app.mr_archive SET sjh=sjh WHERE id=?",a);
            assertThat(repo.get(job).orElseThrow()).isEqualTo(historical);
            assertThat(publish(token,LD.LD06,()->{throw new AssertionError("stale report exposed");})).isFalse();
            long fresh=tx.execute(t->repo.create(a,approver).orElseThrow());
            try{
                assertThat(fresh).isNotEqualTo(job);
                assertThat(repo.latest(a).orElseThrow().id()).isEqualTo(fresh);
                assertThat(repo.latest(a).orElseThrow().verified()).isZero();
                assertThat(repo.get(job).orElseThrow()).isEqualTo(historical);
            }finally{db.update("DELETE FROM app.mrr_archive_manifest WHERE id=?",fresh);}
            System.out.println("LD06 historical_verified=1 stale_current_denied=1 fresh_manifest=1");
        }finally{db.update("DELETE FROM app.mrr_archive_manifest WHERE id=?",job);}
    }
    Fact fact(long master){
        Fact f=new Fact();f.setScanId(scan());f.setArchiveId(master);f.setStatus("SUCCEEDED");
        f.setResultVersion(UUID.randomUUID().toString());f.setOcrText("synthetic");f.setLinesJson("[]");
        f.setContentHash("a".repeat(64));f.setConfidence(.99);return f;
    }
    Job job(long master){
        Job j=new Job();j.setId(UUID.randomUUID().toString());j.setArchiveId(master);j.setOwnerUserId(approver);
        j.setCreatedBy("synthetic");j.setConfigSnapshot("{}");j.setRuleSetVersion("test");j.setLexiconVersion("test");return j;
    }
    @Test void ld07StaleReadCannotReplaceFactAndCancelledJobCannotPublish(){
        start();db.update("UPDATE app.mr_scan SET btype=0 WHERE id=?",scan());Fact old=fact(a);ocr.saveFact(old);
        Job j=job(a);
        try{
            ocr.insert(j);ocr.insertItem(j.getId(),scan());ocr.planned(j.getId(),1);
            String lease=UUID.randomUUID().toString();assertThat(ocr.claim(lease).getId()).isEqualTo(j.getId());
            assertThat(ocr.processing(j.getId(),scan(),lease)).isEqualTo(1);
            UUID binding=issue(a,LD.LD07);Fact late=fact(a);
            runMaster(merge());
            assertThat(publish(binding,LD.LD07,()->ocr.saveFact(late))).isFalse();
            assertThat(ocr.fact(scan()).getResultVersion()).isEqualTo(old.getResultVersion());
            assertThat(ocr.factForCurrentArchive(scan(),b)).isNull();
            UUID current=issue(b,LD.LD07);ocr.cancel(j.getId());
            assertThatThrownBy(()->publish(current,LD.LD07,()->{
                if(!ocr.alive(j.getId(),lease))throw new IllegalStateException("CANCELLED");
                ocr.saveFact(late);
            })).hasMessage("CANCELLED");
            ocr.cancelItems(j.getId());ocr.release(j.getId(),lease);
            Job next=job(b);ocr.insert(next);ocr.insertItem(next.getId(),scan());ocr.planned(next.getId(),1);
            Fact fresh=fact(b);
            try{
                String nextLease=UUID.randomUUID().toString();
                assertThat(ocr.claim(nextLease).getId()).isEqualTo(next.getId());
                assertThat(ocr.processing(next.getId(),scan(),nextLease)).isEqualTo(1);
                assertThat(publish(issue(b,LD.LD07),LD.LD07,()->{
                    assertThat(ocr.alive(next.getId(),nextLease)).isTrue();
                    assertThat(ocr.belongs(scan(),b)).isTrue();
                    ocr.archiveFact(scan(),old.getResultVersion());ocr.saveFact(fresh);
                    ocr.complete(next.getId(),scan(),"NO_MATCH","SUCCEEDED",fresh.getResultVersion(),null);
                    ocr.release(next.getId(),nextLease);
                })).isTrue();
                assertThat(ocr.job(next.getId()).getStatus()).isEqualTo("SUCCESS");
            }finally{
                db.update("DELETE FROM app.mr_smart_classification_job_item WHERE job_id=?",next.getId());
                db.update("DELETE FROM app.mr_smart_classification_job WHERE id=?",next.getId());
            }
            assertThat(ocr.factForCurrentArchive(scan(),b).getResultVersion()).isEqualTo(fresh.getResultVersion());
            assertThat(db.queryForObject("SELECT archive_id FROM app.mr_scan_ocr_history WHERE result_version=?",Long.class,old.getResultVersion())).isEqualTo(a);
            System.out.println("LD07 stale_publish=1 cancel_denied=1 fresh_fact=1 history=1");
        }finally{
            db.update("DELETE FROM app.mr_smart_classification_job_item WHERE job_id=?",j.getId());
            db.update("DELETE FROM app.mr_smart_classification_job WHERE id=?",j.getId());
            db.update("DELETE FROM app.mr_scan_ocr_history WHERE scan_id=?",scan());
            db.update("DELETE FROM app.mr_scan_ocr WHERE scan_id=?",scan());
        }
    }
    @Test void ld08UnchangedTypeVersionDoesNotAuthorizeOldSuggestion(){
        start();db.update("UPDATE app.mr_scan SET btype=0 WHERE id=?",scan());
        Fact f=fact(a);ocr.saveFact(f);Job j=job(a);ocr.insert(j);
        var s=new ClassificationMapper.Suggestion();s.setJobId(j.getId());s.setScanId(scan());
        s.setOriginalType(0);s.setOriginalTypeVersion(classification.scan(scan()).getTypeVersion());
        s.setSuggestedType(3);s.setRuleScore(1.);s.setOcrConfidence(.99);
        s.setRuleSetVersion("test");s.setLexiconVersion("test");s.setOcrContentHash(f.getContentHash());
        s.setOcrResultVersion(f.getResultVersion());s.setMatchedRules("[]");s.setExcludedRules("[]");classification.suggest(s);
        long suggestion=classification.suggestions(j.getId(),0).getFirst().getId();
        try{
            UUID review=issue(a,LD.LD08),automatic=issue(a,LD.LD08);
            runMaster(merge());
            assertThat(classification.scan(scan()).getTypeVersion()).isEqualTo(s.getOriginalTypeVersion());
            for(UUID token:List.of(review,automatic))
                assertThat(publish(token,LD.LD08,()->classification.change(scan(),3,s.getOriginalTypeVersion()))).isFalse();
            assertThat(classification.scan(scan()).getBtype()).isZero();
            assertThat(classification.lockSuggestion(suggestion).getReviewStatus()).isEqualTo("PENDING");
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE scan_id=?",Long.class,scan())).isZero();
            System.out.println("LD08 stale_review_auto_boundary=2 type_writes=0 audit_writes=0 pending=1");
        }finally{
            db.update("DELETE FROM app.mr_image_classification_suggestion WHERE job_id=?",j.getId());
            db.update("DELETE FROM app.mr_smart_classification_job WHERE id=?",j.getId());
            db.update("DELETE FROM app.mr_scan_ocr WHERE scan_id=?",scan());
        }
    }
    @Test void ld09ObjectWrittenBeforeStaleCasRemainsQuarantined(@TempDir Path dir)throws Exception{
        start();db.update("UPDATE app.mr_scan SET folder='synthetic',source_type='LOCAL',source_ref='synthetic.png' WHERE id=?",scan());
        var source=scanMapper.findById(scan());
        assertThat(scanMapper.markMigrationStarted(source,"ld09-claim")).isEqualTo(1);
        UUID token=issue(a,LD.LD09);
        Path object=Files.write(dir.resolve("quarantine-object"),new byte[]{1,2,3});
        String digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(object)));
        // ABA: same source values, different row revision; old CAS alone does not bind revision.
        db.update("UPDATE app.mr_scan SET source_ref='other.png' WHERE id=?",scan());
        db.update("UPDATE app.mr_scan SET source_ref='synthetic.png' WHERE id=?",scan());
        assertThat(publish(token,LD.LD09,()->{
            assertThat(scanMapper.completeClaimedMigration(source,1,"ld09-claim","quarantine-object",3L,"md5")).isEqualTo(1);
        })).isFalse();
        assertThat(scanMapper.findById(scan()).getOssUrl()).isNull();
        assertThat(Files.readAllBytes(object)).containsExactly((byte)1,(byte)2,(byte)3);
        assertThat(digest).isEqualTo("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81");
        // Differential: the real legacy CAS accepts the ABA, but roll it back.
        tx.executeWithoutResult(t->{
            assertThat(scanMapper.completeClaimedMigration(source,1,"ld09-claim","quarantine-object",3L,"md5")).isEqualTo(1);
            t.setRollbackOnly();
        });
        assertThat(scanMapper.findById(scan()).getOssUrl()).isNull();
        Files.delete(object);assertThat(Files.exists(object)).isFalse();
        System.out.println("LD09 aba_denied=1 published=0 quarantined=1 isolated_cleanup=1");
    }
    @Test void ld10OldInstanceAndLatePutCannotReopenOldAssociation(){
        start();
        var first=new GenerationAwareScanCache("synthetic",Caffeine.newBuilder().build());
        var second=new GenerationAwareScanCache("synthetic",Caffeine.newBuilder().build());
        var oldView=first.lookupView();
        first.put("source",scanMapper.findById(scan()));second.put("source",scanMapper.findById(scan()));
        UUID firstBound=issue(a,LD.LD10),secondBound=issue(a,LD.LD10);
        var stale=scanMapper.findById(scan());runMaster(merge());first.clear();
        oldView.put("late",stale);assertThat(first.get("late")).isNull();
        assertThat(second.get("source",com.weepwood.imgapi.entity.Scan.class).getArchiveId()).isEqualTo(a);
        for(UUID bound:List.of(firstBound,secondBound))
            assertThat(publish(bound,LD.LD10,()->{throw new AssertionError("old cache returned");})).isFalse();
        second.clear();
        assertThat(publish(issue(b,LD.LD10),LD.LD10,()->{
            first.put("target",scanMapper.findById(scan()));
            assertThat(first.get("target",com.weepwood.imgapi.entity.Scan.class).getArchiveId()).isEqualTo(b);
        })).isTrue();
        System.out.println("LD10 two_instance_candidate_denied=2 late_put=0 fresh=1");
    }
    @Test void ld11ApprovalEvidenceCannotBeReplayedAfterMembershipChange(){
        start();UUID repair=issue(b,LD.LD11),census=issue(b,LD.LD11),patient=issue(b,LD.LD11);
        var before=db.queryForList("SELECT id,artifact,state FROM "+T+" ORDER BY id");
        runMaster(merge());
        for(UUID bound:List.of(repair,census,patient))
            assertThat(publish(bound,LD.LD11,()->{throw new AssertionError("stale approval executed");})).isFalse();
        assertThat(db.queryForList("SELECT id,artifact,state FROM "+T+" ORDER BY id")).isEqualTo(before);
        as(nurse);assertThatThrownBy(()->publish(repair,LD.LD11,()->{})).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        as(approver);assertThat(publish(issue(b,LD.LD11),LD.LD11,()->link(Family.SCAN,b))).isTrue();
        System.out.println("LD11 synthetic_evidence_denied=3 historical=3 unauthorized=1 fresh=1");
    }
    @Test void ld11RealApprovedRepairRemainsHistoricalAfterMerge(){
        start();
        long unlinked=source(Family.SCAN,B,null);
        long run=db.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','synthetic') RETURNING id",Long.class);
        long issueId=db.queryForObject("""
            INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,sjh,detail)
            VALUES (?,'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED','synthetic','WARNING','mr_scan',?,?,?,'synthetic') RETURNING id
            """,Long.class,run,Long.toString(unlinked),BAH,B);
        var service=new com.weepwood.imgapi.service.DataQualityRepairOrderService(db,
            new com.weepwood.imgapi.service.impl.DataQualityServiceImpl(db,new io.micrometer.core.instrument.simple.SimpleMeterRegistry()),
            org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class),
            org.mockito.Mockito.mock(com.weepwood.imgapi.service.MaintenanceModeService.class),
            true,access,new org.springframework.cache.concurrent.ConcurrentMapCacheManager());
        try{
            as(proposer);long order=tx.execute(t->service.propose(issueId,proposer).id());
            as(approver);
            assertThat(tx.execute(t->service.approve(order,approver)).status()).isEqualTo("APPROVED");
            UUID binding=issue(b,LD.LD11);
            runMaster(merge());
            assertThat(publish(binding,LD.LD11,()->service.apply(order,approver))).isFalse();
            assertThat(service.get(order).status()).isEqualTo("APPROVED");
            assertThat(service.events(order,0)).extracting(com.weepwood.imgapi.service.DataQualityRepairOrderService.Event::action)
                .containsExactly("PROPOSED","APPROVED");
            assertThat(db.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,unlinked)).isNull();
            System.out.println("LD11 real_approved_repair_denied=1 historical_events=2 link_writes=0");
        }finally{
            db.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id IN (SELECT id FROM app.mrr_data_quality_repair_order WHERE issue_id=?)",issueId);
            db.update("DELETE FROM app.mrr_data_quality_repair_order WHERE issue_id=?",issueId);
            db.update("DELETE FROM app.mrr_data_quality_issue WHERE id=?",issueId);
            db.update("DELETE FROM app.mrr_data_quality_run WHERE id=?",run);
        }
    }
    @Test void ld12LogicalBackupRestoreRetainsFourSourcesAndAudit(@TempDir Path dir)throws Exception{
        start();UUID old=issue(a,LD.LD12);
        MasterPlan fail=merge();readyMaster(fail);
        assertThatThrownBy(()->applyMaster(fail,true)).hasMessage("INJECTED");
        masterPaired(fail,"ROLLED_BACK");MasterPlan ok=merge();runMaster(ok);
        var tables=new ArrayList<>(TABLES);tables.addAll(List.of("mrr_test_master_state","mrr_test_master_history","mrr_test_master_plan","mrr_test_master_event","mrr_test_ld_token"));
        String url=System.getenv("MRR_TEST_POSTGRES_URL");
        assertThat(url).matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/imgapi");
        Path tools=Path.of(Objects.requireNonNull(System.getenv("MRR_LD_BACKUP_BIN")));
        String port=url.substring(url.lastIndexOf(':')+1,url.lastIndexOf('/'));
        String name="ld_restore_"+UUID.randomUUID().toString().replace("-","");
        Path dump=dir.resolve("backup.dump");
        pg(tools,"pg_dump",port,"-Fc","-f",dump.toString(),"imgapi");
        assertThat(Files.size(dump)).isPositive();
        db.execute("CREATE DATABASE "+name);
        try{
            pg(tools,"pg_restore",port,"--exit-on-error","-d",name,dump.toString());
            var restored=new JdbcTemplate(new DriverManagerDataSource(url.replace("/imgapi","/"+name),postgresqlUsername(),postgresqlPassword()));
            for(String table:tables){
                String query="SELECT to_jsonb(t)::text FROM app."+table+" t ORDER BY to_jsonb(t)::text";
                assertThat(restored.queryForList(query,String.class)).isEqualTo(db.queryForList(query,String.class));
            }
            assertThat(restored.queryForObject("SELECT status FROM "+M+" WHERE id=?",String.class,a)).isEqualTo("RETIRED");
            assertThat(restored.queryForObject("SELECT state FROM "+T+" WHERE id=?",String.class,old)).isEqualTo("ISSUED");
            assertThat(restored.queryForObject("SELECT count(*) FROM "+E,Long.class)).isEqualTo(8L);
            assertThatThrownBy(()->restored.update("DELETE FROM app.mr_archive WHERE id=?",a)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            for(Family family:Family.values())assertThat(restored.queryForObject("SELECT archive_id FROM app."+family.table+" WHERE id=?",Long.class,ids.get(family))).isEqualTo(b);
            System.out.println("LD12 dump_bytes="+Files.size(dump)+" tables_equal="+tables.size()+" sources=4 audit=8 rollback=1 retired_delete_denied=1");
        }finally{db.execute("DROP DATABASE "+name);}
    }
    void pg(Path tools,String binary,String port,String... args)throws Exception{
        var cmd=new ArrayList<>(List.of(tools.resolve(binary).toString(),"-h","127.0.0.1","-p",port,"-U",postgresqlUsername(),"-w"));
        cmd.addAll(List.of(args));var pb=new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("PGPASSWORD",postgresqlPassword());
        var p=pb.start();
        if(!p.waitFor(45,java.util.concurrent.TimeUnit.SECONDS)){
            p.destroyForcibly();p.waitFor();throw new AssertionError("synthetic backup tool timeout");
        }
        assertThat(p.exitValue()).as(new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).isZero();
    }
}
