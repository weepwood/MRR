package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.dto.req.ArchiveExportJobRequest;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.impl.*;
import com.weepwood.imgapi.storage.LocalImageStorage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntSupplier;
import static org.assertj.core.api.Assertions.*;

/** Isolated adapter around real export service, worker, repository and managed file handle.
 * No production registration. Inherits the synthetic master and drain protocol.
 */
@org.springframework.test.context.TestPropertySource(properties={"mybatis.configuration.map-underscore-to-camel-case=true","mybatis.mapper-locations=classpath*:mapper/*.xml"})
@org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
class ArchiveExportVersionFenceExperiment extends ArchiveExternalVersionFenceExperiment {
    static final String X="app.mrr_test_export_binding";
    @Autowired AuthUserMapper users;
    @Autowired AuthRoleMapper roles;
    ArchiveExportJobRepository repo;
    ArchiveExportServiceImpl exporter;
    ArchiveExportExecutionAccess realAccess;
    ArchiveExportJobService jobs;
    ArchiveExportTempFileManager files;
    TransactionTemplate joined;
    final Map<String,Runnable> pending=new HashMap<>();
    final List<String> created=new ArrayList<>();
    final ArrayDeque<Runnable> queue=new ArrayDeque<>();
    final ThreadLocal<Work> running=new ThreadLocal<>();
    boolean exportGuarded,exportEnabled;
    volatile Runnable beforeWrite=()->{},afterWrite=()->{};
    final java.util.concurrent.atomic.AtomicInteger workerPrepares=new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicInteger completedWriters=new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicInteger publishAttempts=new java.util.concurrent.atomic.AtomicInteger();
    record Binding(Bound bound,String request,String members){}
    static final class Work {final String job;UUID lease;Work(String job){this.job=job;}}

    @BeforeEach void setupExport()throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.export.fence.synthetic")).isTrue();
        assertThat(externalGuarded).isTrue();exportGuarded=true;
        db.execute("""
          CREATE TABLE app.mrr_test_export_binding(
            job_id uuid PRIMARY KEY REFERENCES app.archive_export_job(id) ON DELETE RESTRICT,
            master_id bigint NOT NULL REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
            generation bigint NOT NULL,scope_hash text NOT NULL,code_key text NOT NULL,
            request_hash text NOT NULL,members text NOT NULL);
          """);
        joined=new TransactionTemplate(manager);joined.setTimeout(10);
        repo=new ArchiveExportJobRepository(db);
        var settings=new ImageProperties();settings.setBasePath(root.toString());
        var scanService=new ScanServiceImpl(scanMapper,null,access,null);
        var storage=new LocalImageStorage(settings);
        exporter=new ArchiveExportServiceImpl(scanService,storage){
            @Override public BatchZipExport prepareArchive(String bah,String sjh){
                return checkedPrepare(()->super.prepareArchive(bah,sjh));
            }
            @Override public BatchZipExport prepareSelectedArchive(List<String> ids){
                return checkedPrepare(()->super.prepareSelectedArchive(ids));
            }
            @Override public void writeBatchZip(BatchZipExport export,OutputStream out,ExportProgress progress)throws IOException{
                beforeWrite.run();super.writeBatchZip(export,out,progress);completedWriters.incrementAndGet();afterWrite.run();
            }
            @Override public void writeBatchPdf(BatchZipExport export,OutputStream out,ExportProgress progress)throws IOException{
                beforeWrite.run();super.writeBatchPdf(export,out,progress);completedWriters.incrementAndGet();afterWrite.run();
            }
        };
        realAccess=new ArchiveExportExecutionAccess(users,roles,manager);
        var fencedAccess=new ArchiveExportExecutionAccess(users,roles,manager){
            @Override public void require(ArchiveExportJob job){
                super.require(job);
                Work work=running.get();
                // Completed downloads are already in the transaction opened by download().
                if (work == null && "SUCCESS".equals(job.getStatus())) {
                    locks(); validate(job.getId()); return;
                }
                if(work==null||!work.job.equals(job.getId()))throw stale();
                joined.executeWithoutResult(t->{
                    locks();Binding b=validate(job.getId());
                    if(work.lease==null)work.lease=registerLease(b,"EXPORT_WORK",job.getId());
                });
            }
            @Override public int publish(ArchiveExportJob job,IntSupplier update){
                // Real account publication lock first, then the version fence and SUCCESS CAS.
                publishAttempts.incrementAndGet();
                return super.publish(job,()->{
                    locks();validate(job.getId());
                    Work work=running.get();
                    if(work==null||work.lease==null||!work.job.equals(job.getId()))throw stale();
                    return update.getAsInt();
                });
            }
        };
        var props=new ArchiveExportProperties();props.setTempDirectory(root.resolve("exports").toString());
        files=new ArchiveExportTempFileManager(props);files.initialize();
        jobs=new ArchiveExportJobService(exporter,repo,files,props,queue::add,fencedAccess);
    }
    @AfterEach void cleanupExport(){
        if(!exportGuarded)return;
        db.execute("DROP TABLE IF EXISTS "+X);
        for(String id:created)db.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS uuid)",id);
    }
    BusinessException stale(){return new BusinessException(409,"synthetic export identity changed");}
    void exportOn(){if(!exportEnabled)throw new BusinessException(503,"synthetic export fence OFF");}
    void startExport(){startFence();exportEnabled=true;}
    AuthSession owner(){
        var actor=new AuthSession();actor.setId(approver);actor.setUsername("synthetic-export-owner");
        actor.setPermissions(List.of("record:read","record:download","record:pdf:export"));return actor;
    }
    String requestHash(ArchiveExportJob j){
        return hash(Arrays.asList(j.getId(),j.getOwnerUserId(),j.getFormat(),j.getScope(),j.getBah(),j.getSjh(),j.getScanIds()).toString());
    }
    String members(ArchiveExportService.BatchZipExport export){
        return export.items().stream().map(item->item.getScanId()).sorted().map(String::valueOf).reduce((a,b)->a+","+b).orElse("");
    }
    void exactMembers(long master,ArchiveExportService.BatchZipExport export){
        if(export.itemCount()==0||export.itemCount()>16||export.items().stream().map(i->i.getScanId()).distinct().count()!=export.itemCount())throw stale();
        for(var item:export.items()){
            var scan=scanMapper.findById(item.getScanId());
            if(scan==null||!Objects.equals(scan.getArchiveId(),master)||!com.weepwood.imgapi.entity.PathDO.fromScan(scan).equals(item))throw stale();
        }
    }
    ArchiveExportJob job(String id){return repo.findById(id).orElseThrow();}
    Binding validate(String id){
        exportOn();
        var rows=db.query("SELECT master_id,generation,scope_hash,code_key,request_hash,members FROM "+X+" WHERE job_id=CAST(? AS uuid)",
            (r,n)->new Binding(new Bound(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4)),r.getString(5),r.getString(6)),id);
        if(rows.size()!=1)throw stale();
        Binding b=rows.getFirst();
        try{if(!b.bound.equals(current(b.bound.master())))throw stale();}
        catch(BusinessException ex){throw stale();}
        if(!b.request.equals(requestHash(job(id))))throw stale();
        return b;
    }
    ArchiveExportService.BatchZipExport checkedPrepare(java.util.function.Supplier<ArchiveExportService.BatchZipExport> action){
        Work work=running.get();
        if(work==null)return action.get(); // Creation path under the same lock.
        return joined.execute(t->{
            locks();Binding b=validate(work.job);
            workerPrepares.incrementAndGet();
            var export=action.get();exactMembers(b.bound.master(),export);
            if(!members(export).equals(b.members))throw stale();
            return export;
        });
    }
    String createExport(long master,String format,List<Integer> selected){
        exportOn();
        String id=tx.execute(t->{
            locks();Bound b=current(master);
            var code=db.queryForMap("SELECT bah,sjh FROM app.mr_archive WHERE id=?",master);
            var req=new ArchiveExportJobRequest();req.setFormat(format);
            req.setBah((String)code.get("bah"));req.setSjh((String)code.get("sjh"));
            req.setIds(selected.stream().map(String::valueOf).toList());
            var prepared=selected.isEmpty()?exporter.prepareArchive(req.getBah(),req.getSjh()):exporter.prepareSelectedArchive(req.getIds());
            exactMembers(master,prepared);
            var response=jobs.create(owner(),req);
            created.add(response.id());
            ArchiveExportJob j=job(response.id());realAccess.require(j);
            db.update("INSERT INTO "+X+" VALUES (CAST(? AS uuid),?,?,?,?,?,?)",j.getId(),master,b.generation(),b.scope(),b.key(),requestHash(j),members(prepared));
            return j.getId();
        });
        assertThat(queue).hasSize(1);pending.put(id,queue.removeFirst());return id;
    }
    UUID registerLease(Binding b,String stage,String job){
        UUID lease=UUID.randomUUID();
        db.update("INSERT INTO "+T+" VALUES (?,?,?,?,?,'OPEN',?)",lease,b.bound.master(),b.bound.generation(),b.bound.scope(),stage,job);
        return lease;
    }
    void releaseLease(UUID lease){
        tx.executeWithoutResult(t->{
            locks();
            if(db.update("UPDATE "+T+" SET state='DONE' WHERE id=? AND state='OPEN'",lease)!=1)throw new IllegalStateException("LEASE_NOT_CONFIRMED");
        });
    }
    long exportOpen(long id){
        return db.queryForObject("SELECT count(*) FROM "+T+" WHERE master_id=? AND stage IN ('EXPORT_WORK','EXPORT_DOWNLOAD') AND state='OPEN'",Long.class,id);
    }
    Runnable worker(String id){
        Runnable actual=Objects.requireNonNull(pending.remove(id));return ()->{
            Work work=new Work(id);running.set(work);
            try{
                actual.run();
                if(work.lease!=null){
                    if(!Set.of("SUCCESS","FAILED","CANCELLED").contains(job(id).getStatus()))throw new IllegalStateException("UNCONFIRMED_WORKER");
                    releaseLease(work.lease);
                }
            }finally{running.remove();}
        };
    }
    void runExport(String id){worker(id).run();}
    final class ExportDownload implements AutoCloseable{
        private final ArchiveExportTempFileManager.DownloadLease handle;final UUID lease;
        private boolean resourceClosed,confirmed;
        ExportDownload(ArchiveExportTempFileManager.DownloadLease handle,UUID lease){this.handle=handle;this.lease=lease;}
        synchronized byte[] bytes()throws IOException{
            if(resourceClosed)throw new IOException("closed");
            var out=new ByteArrayOutputStream();byte[] b=new byte[1024];int n;
            while((n=handle.read(b,0,b.length))!=-1)out.write(b,0,n);
            return out.toByteArray();
        }
        @Override public synchronized void close()throws IOException{
            if(confirmed)return;
            if(!resourceClosed){handle.close();resourceClosed=true;}
            releaseLease(lease);confirmed=true;
        }
    }
    ExportDownload download(String id){
        var opened=new java.util.concurrent.atomic.AtomicReference<ArchiveExportTempFileManager.DownloadLease>();
        try{
            return tx.execute(t->{
                locks();Binding b=validate(id);realAccess.require(job(id));
                try{
                    var handle=jobs.openDownload(owner(),id);opened.set(handle);
                    return new ExportDownload(handle,registerLease(b,"EXPORT_DOWNLOAD",id));
                }catch(IOException ex){throw new UncheckedIOException(ex);}
            });
        }catch(RuntimeException|Error ex){
            if(opened.get()!=null)try{opened.get().close();}catch(IOException close){ex.addSuppressed(close);}
            throw ex;
        }
    }
    void rejectExport(org.assertj.core.api.ThrowableAssert.ThrowingCallable action){
        assertThatThrownBy(action).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(409));
    }
    byte[] png(int rgb)throws IOException{
        var image=new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,rgb);
        var out=new ByteArrayOutputStream();assertThat(javax.imageio.ImageIO.write(image,"png",out)).isTrue();return out.toByteArray();
    }
    void fixture()throws IOException{
        startExport();localize(Math.toIntExact(ids.get(Family.SCAN)),"moved.png",png(0xff0000));
        localScan(b,B,"existing.png",png(0x0000ff));localScan(c,C,"unrelated.png",png(0x00ff00));
    }
    void mergeDrained(){
        drain(a,b);MasterPlan p=merge();readyMaster(p);mutate(p,false);masterPaired(p,"COMMITTED");reopenAfterCommit(b);
    }
    void assertFile(String id,int count)throws IOException{
        var j=job(id);assertThat(j.getStatus()).isEqualTo("SUCCESS");
        byte[] bytes;try(var d=download(id)){bytes=d.bytes();}
        assertThat((long)bytes.length).isEqualTo(j.getOutputBytes());
        assertThat(org.apache.commons.codec.digest.DigestUtils.sha256Hex(bytes)).isEqualTo(j.getSha256());
        if("ZIP".equals(j.getFormat())){
            int n=0;
            try(var zip=new java.util.zip.ZipInputStream(new ByteArrayInputStream(bytes))){
                while(zip.getNextEntry()!=null){assertThat(javax.imageio.ImageIO.read(new ByteArrayInputStream(zip.readAllBytes()))).isNotNull();n++;}
            }
            assertThat(n).isEqualTo(count);
        }else{
            try(var pdf=new com.itextpdf.kernel.pdf.PdfDocument(new com.itextpdf.kernel.pdf.PdfReader(new ByteArrayInputStream(bytes)))){
                assertThat(pdf.getNumberOfPages()).isEqualTo(count);
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"ZIP","PDF"})
    void ld03And05OldPendingAndSuccessAfterMergeAreRejected(String format)throws Exception{
        fixture();int moved=Math.toIntExact(ids.get(Family.SCAN));
        String pendingSource=createExport(a,format,List.of(moved)),pendingTarget=createExport(b,format,List.of());
        String doneSource=createExport(a,format,List.of(moved)),doneTarget=createExport(b,format,List.of());
        String unaffected=createExport(c,format,List.of());
        for(String id:List.of(doneSource,doneTarget,unaffected)){runExport(id);assertFile(id,1);}
        var oldSource=job(doneSource);var oldTarget=job(doneTarget);
        mergeDrained();
        int prepares=workerPrepares.get(),writers=completedWriters.get(),publishes=publishAttempts.get();
        for(String id:List.of(pendingSource,pendingTarget)){
            runExport(id);assertThat(job(id).getStatus()).isEqualTo("FAILED");assertThat(job(id).getOutputBytes()).isZero();
        }
        assertThat(workerPrepares.get()).isEqualTo(prepares);
        assertThat(completedWriters.get()).isEqualTo(writers);
        assertThat(publishAttempts.get()).isEqualTo(publishes);
        for(String id:List.of(doneSource,doneTarget))rejectExport(()->download(id));
        assertThat(job(doneSource).getSha256()).isEqualTo(oldSource.getSha256());assertThat(job(doneTarget).getSha256()).isEqualTo(oldTarget.getSha256());
        assertThat(Path.of(oldSource.getFilePath())).exists();assertThat(Path.of(oldTarget.getFilePath())).exists();
        assertFile(unaffected,1);
        String fresh=createExport(b,format,List.of());runExport(fresh);assertFile(fresh,2);
        assertThat(exportOpen(a)+exportOpen(b)+exportOpen(c)).isZero();
        System.out.println("LD03_05 "+format+" pending_denied=2 old_success_download_denied=2 historical_files_retained=2 fresh_members=2 unaffected=1");
    }
    @ParameterizedTest @ValueSource(strings={"ZIP","PDF"})
    void ld04RealWriterCannotPublishAfterSourceVersionChanges(String format)throws Exception{
        fixture();int moved=Math.toIntExact(ids.get(Family.SCAN));String id=createExport(a,format,List.of(moved));
        afterWrite=()->{
            db.update("UPDATE app.mr_scan SET pages=pages+1 WHERE id=?",moved);
            db.update("UPDATE app.mr_scan SET pages=pages-1 WHERE id=?",moved);
        };
        runExport(id);
        assertThat(workerPrepares.get()).isEqualTo(1);assertThat(completedWriters.get()).isEqualTo(1);
        assertThat(publishAttempts.get()).isEqualTo(1);
        var j=job(id);assertThat(j.getStatus()).isEqualTo("FAILED");assertThat(j.getOutputBytes()).isZero();
        assertThat(j.getFilePath()).isNotBlank();assertThat(Path.of(j.getFilePath())).doesNotExist();
        rejectExport(()->download(id));assertThat(exportOpen(a)).isZero();
        System.out.println("LD04 "+format+" real_writer_completed=1 ABA_publish_denied=1 failed_output_cleaned=1");
    }
    private ArchiveExportJobService application() {
        var props = new ArchiveExportProperties();
        props.setTempDirectory(root.resolve("exports").toString());
        return new ArchiveExportJobService(exporter, repo, files, props, Runnable::run, realAccess);
    }

    private void runApplicationJob(ArchiveExportJobService service, String id) {
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "runJob", id);
    }

    private org.springframework.mock.web.MockHttpServletRequest request(String method) {
        var request = new org.springframework.mock.web.MockHttpServletRequest(method, "/download");
        request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, owner());
        return request;
    }

    @ParameterizedTest
    @ValueSource(strings = {"ZIP", "PDF"})
    void changedMembersDenyPendingSelectedCompletedAndResumedExportsWithoutCandidate(String format) throws Exception {
        fixture();
        var service = application();
        var controller = new com.weepwood.imgapi.controller.ArchiveExportJobController(service,
                org.mockito.Mockito.mock(DeploymentReadinessService.class));
        String pendingId = createExport(b, format, List.of());
        String successId = createExport(b, format, List.of());
        String selected = createExport(a, format, List.of(Math.toIntExact(ids.get(Family.SCAN))));
        runApplicationJob(service, successId);
        runApplicationJob(service, selected);
        assertFile(successId, 1);
        assertFile(selected, 1);
        var firstRequest = request("GET");
        var initial = controller.download(successId, "bytes=0-2", firstRequest);
        assertThat(initial.getStatusCode().value()).isEqualTo(206);
        var out = new ByteArrayOutputStream();
        Objects.requireNonNull(initial.getBody()).writeTo(out);
        assertThat(out.size()).isEqualTo(3);
        assertThat(com.weepwood.imgapi.audit.ExportTransferAudit.from(firstRequest).complete()).isTrue();
        assertThat(job(successId).getDownloadCount()).isEqualTo(1);

        mergeDrained();
        runApplicationJob(service, pendingId);
        assertThat(job(pendingId).getStatus()).isEqualTo("FAILED");
        assertThat(job(pendingId).getPlannedCount()).isOne();
        assertThat(job(pendingId).getOutputBytes()).isZero();
        assertThat(job(pendingId).getErrorMessage()).isEqualTo(com.weepwood.imgapi.utils.ArchiveImageReadGuard.EXPORT_SOURCE_MESSAGE);
        rejectExport(() -> service.openDownload(owner(), selected));
        rejectExport(() -> controller.download(successId, null, request("GET")));
        rejectExport(() -> controller.download(successId, null, request("HEAD")));
        var resume = request("GET");
        resume.addHeader("If-Range", initial.getHeaders().getETag());
        rejectExport(() -> controller.download(successId, "bytes=3-", resume));
        assertThat(com.weepwood.imgapi.audit.ExportTransferAudit.from(resume)).isNull();
        assertThat(job(successId).getDownloadCount()).isOne();
        assertThat(Path.of(job(successId).getFilePath())).exists();
        rejectExport(() -> download(pendingId));
        rejectExport(() -> download(successId));
        System.out.println("LD03_05 APPLICATION " + format + " pending_denied=1 selected_denied=1 get_head_resume_denied=3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ZIP", "PDF"})
    void applicationRechecksAfterWriterEvenWhenPageCountAndValueReturnToOriginal(String format) throws Exception {
        fixture();
        var service = application();
        int scan = Math.toIntExact(ids.get(Family.SCAN));
        String id = createExport(a, format, List.of(scan));
        afterWrite = () -> {
            db.update("UPDATE app.mr_scan SET pages=pages+1 WHERE id=?", scan);
            db.update("UPDATE app.mr_scan SET pages=pages-1 WHERE id=?", scan);
        };
        runApplicationJob(service, id);
        assertThat(completedWriters.get()).isOne();
        assertThat(job(id).getStatus()).isEqualTo("FAILED");
        assertThat(job(id).getOutputBytes()).isZero();
        assertThat(Path.of(job(id).getFilePath())).doesNotExist();
        rejectExport(() -> service.openDownload(owner(), id));
    }

    @Test void losingTheSelectedScanAfterPreparationCannotPublishTheWrittenFile() throws Exception {
        fixture();
        var service = application();
        int scan = Math.toIntExact(ids.get(Family.SCAN));
        String id = createExport(a, "ZIP", List.of(scan));
        beforeWrite = () -> assertThat(db.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?", scan)).isOne();
        runApplicationJob(service, id);
        assertThat(completedWriters.get()).isOne();
        assertThat(job(id).getStatus()).isEqualTo("FAILED");
        assertThat(job(id).getOutputBytes()).isZero();
        assertThat(Path.of(job(id).getFilePath())).doesNotExist();
        rejectExport(() -> service.openDownload(owner(), id));
    }

    @Test void pendingAndWritingJobsStopWhenTheAccountIsRevoked() throws Exception {
        fixture();
        var service = application();
        String writing = createExport(b, "ZIP", List.of());
        String pendingId = createExport(a, "PDF", List.of());
        afterWrite = () -> db.update("UPDATE app.mr_auth_user SET must_change_password=true WHERE id=?", approver);
        runApplicationJob(service, writing);
        runApplicationJob(service, pendingId);
        assertThat(completedWriters.get()).isOne();
        for (String id : List.of(writing, pendingId)) {
            assertThat(job(id).getStatus()).isEqualTo("FAILED");
            assertThat(job(id).getErrorMessage()).isEqualTo("导出任务授权已失效，请重新发起");
            assertThat(job(id).getOutputBytes()).isZero();
            assertThat(job(id).getDownloadCount()).isZero();
        }
        assertThat(Path.of(job(writing).getFilePath())).doesNotExist();
    }

    @Test void noBackfillForUnboundJobsAndNoDownloadOnRevokedAccount() throws Exception {
        fixture();
        var service = application();
        String id = createExport(b, "ZIP", List.of());
        runApplicationJob(service, id);
        assertFile(id, 1);
        db.update("UPDATE app.mr_auth_user SET must_change_password=true WHERE id=?", approver);
        assertThatThrownBy(() -> service.openDownload(owner(), id)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getCode()).isEqualTo(403));
        db.update("UPDATE app.mr_auth_user SET must_change_password=false WHERE id=?", approver);
        String pendingId = createExport(a, "ZIP", List.of());
        db.update("UPDATE app.archive_export_job SET source_revision=NULL WHERE id IN (CAST(? AS uuid), CAST(? AS uuid))", id, pendingId);
        runApplicationJob(service, pendingId);
        assertThat(job(pendingId).getStatus()).isEqualTo("FAILED");
        assertThat(job(pendingId).getSourceRevision()).isNull();
        assertThat(job(pendingId).getFilePath()).isNull();
        rejectExport(() -> service.openDownload(owner(), id));
        assertThat(job(id).getSourceRevision()).isNull();
        assertThat(job(id).getDownloadCount()).isZero();
    }

    @Test void unboundTamperedAndCorruptExportFailsClosed()throws Exception{
        fixture();
        String unbound=createExport(a,"ZIP",List.of());db.update("DELETE FROM "+X+" WHERE job_id=CAST(? AS uuid)",unbound);
        runExport(unbound);assertThat(job(unbound).getStatus()).isEqualTo("FAILED");
        String tampered=createExport(a,"ZIP",List.of());
        db.update("UPDATE app.archive_export_job SET sjh=? WHERE id=CAST(? AS uuid)",B,tampered);
        runExport(tampered);assertThat(job(tampered).getStatus()).isEqualTo("FAILED");
        assertThat(workerPrepares.get()).isZero();assertThat(completedWriters.get()).isZero();
        String corrupt=createExport(a,"ZIP",List.of());runExport(corrupt);assertFile(corrupt,1);
        Path output=Path.of(job(corrupt).getFilePath());byte[] bytes=Files.readAllBytes(output);bytes[0]^=1;Files.write(output,bytes);
        rejectExport(()->download(corrupt));assertThat(exportOpen(a)).isZero();
        exportEnabled=false;
        assertThatThrownBy(()->createExport(a,"ZIP",List.of())).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(503));
    }
    @Test void ld04IndependentWorkerDrainBlocksMergeAndPublication()throws Exception{
        fixture();String id=createExport(a,"ZIP",List.of());
        var writing=new CountDownLatch(1);var resume=new CountDownLatch(1);
        beforeWrite=()->{writing.countDown();try{if(!resume.await(10,TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");}
            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException(ex);}};
        var pool=Executors.newSingleThreadExecutor();var future=pool.submit(worker(id));
        try{
            assertThat(writing.await(10,TimeUnit.SECONDS)).isTrue();assertThat(exportOpen(a)).isEqualTo(1L);
            drain(a,b);MasterPlan blocked=merge();readyMaster(blocked);String before=masterEvidence();
            assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");masterPaired(blocked,"ROLLED_BACK");
            assertThat(masterEvidence()).isEqualTo(before);
            resume.countDown();future.get(10,TimeUnit.SECONDS);
            assertThat(job(id).getStatus()).isEqualTo("FAILED");assertThat(job(id).getOutputBytes()).isZero();
            assertThat(exportOpen(a)).isZero();
            mergeDrained();rejectExport(()->download(id));
            System.out.println("LD04 DRAIN worker_block=1 merge_rollback=1 publish_denied=1 retry_commit=1");
        }finally{resume.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue();}
    }
    @Test void ld05ActualDownloadHandlePinsUntilCloseAndRollbackDoesNotReopen()throws Exception{
        fixture();String id=createExport(b,"ZIP",List.of());runExport(id);
        try(var d=download(id)){
            drain(a,b);rejectExport(()->download(id));
            MasterPlan blocked=merge();readyMaster(blocked);
            assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");masterPaired(blocked,"ROLLED_BACK");
            assertThat(exportOpen(b)).isEqualTo(1L);
            assertThat(org.apache.commons.codec.digest.DigestUtils.sha256Hex(d.bytes())).isEqualTo(job(id).getSha256());
        }
        assertThat(exportOpen(b)).isZero();
        MasterPlan bad=merge();readyMaster(bad);String before=masterEvidence();
        assertThatThrownBy(()->mutate(bad,true)).hasMessage("INJECTED");masterPaired(bad,"ROLLED_BACK");
        assertThat(masterEvidence()).isEqualTo(before);rejectExport(()->download(id));
        mergeDrained();rejectExport(()->download(id));
        assertThat(job(id).getStatus()).isEqualTo("SUCCESS");
        System.out.println("LD05 DRAIN new_download_denied=1 open_handle_drained=1 rollback_keeps_closed=1 old_download_denied=1");
    }
}
