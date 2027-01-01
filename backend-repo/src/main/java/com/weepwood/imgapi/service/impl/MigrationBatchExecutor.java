package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.resp.OssUploadResult;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.MigrationArchiveRecord;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.IntPredicate;
import static com.weepwood.imgapi.service.impl.MigrationValues.trimToNull;
import static com.weepwood.imgapi.service.impl.MigrationValues.number;

final class MigrationBatchExecutor {
    private final ScanMapper scanMapper;
    private final MigrationJobMapper migrationJobMapper;
    private final MigrationImageUploader uploader;
    private final MigrationArchiveHistoryQuery archiveHistory;
    private final TransactionTemplate checkpoints;
    private final IntSupplier concurrency;
    private final IntPredicate diskHeadroom;
    private final Runnable invalidate;

    MigrationBatchExecutor(ScanMapper scanMapper,
                           MigrationJobMapper migrationJobMapper,
                           MigrationImageUploader uploader,
                           MigrationArchiveHistoryQuery archiveHistory,
                           PlatformTransactionManager transactionManager,
                           IntSupplier concurrency,
                           IntPredicate diskHeadroom,
                           Runnable invalidate) {
        this.scanMapper = scanMapper;
        this.migrationJobMapper = migrationJobMapper;
        this.uploader = uploader;
        this.archiveHistory = archiveHistory;
        this.checkpoints = new TransactionTemplate(transactionManager);
        this.checkpoints.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.concurrency = concurrency;
        this.diskHeadroom = diskHeadroom;
        this.invalidate = invalidate;
    }

    private static final Logger logger = LoggerFactory.getLogger(MigrationServiceImpl.class);
    private static final int JOB_BATCH_SIZE = 100;
    private static final int AUTO_MAX_RETRY_ROUNDS=3;
    private static final long AUTO_MAX_RETRY_WAIT_MILLIS=180_000L;

    void runMigrationJobOwned(Long jobId,MigrationExecutionFence.Lease lease){
        try{lease.check();runMigrationJobInternal(jobId,lease);}
        catch (MigrationExecutionFence.Unavailable lost) {
            invalidate.run();
            logger.warn("Migration execution ownership lost; offline recovery required");
        }
        catch (RuntimeException unexpected) {
            invalidate.run();
            throw unexpected;
        }
        finally{
            // Complete JDBC fence cleanup before returning the interrupt to the executor.
            boolean interrupted=Thread.interrupted();
            try{lease.close();}
            finally{if(interrupted)Thread.currentThread().interrupt();}
        }
    }

    private void runMigrationJobInternal(Long jobId,MigrationExecutionFence.Lease lease) {
        MigrationJob job = migrationJobMapper.findById(jobId);
        if (job == null) {
            logger.error("Migration job {} was not visible after creation", jobId);
            return;
        }

        long plannedTotal = job.getTotalCount() == null ? 0 : job.getTotalCount();
        long processed = 0;
        long failed = 0;
        boolean claimed = false;

        try {
            if (Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId))) {
                cancelUnstartedJob(jobId);
                return;
            }

            lease.check();
            Date startedAt = new Date();
            if (migrationJobMapper.markRunning(jobId, startedAt) == 0) {
                if (Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId))) {
                    cancelUnstartedJob(jobId);
                } else {
                    logger.warn("Migration job {} could not transition from pending to running", jobId);
                }
                return;
            }

            claimed = true;
            if ("auto".equals(job.getMode())) {
                runAutomaticJob(job,lease);
                return;
            }
            if ("archive".equals(job.getMigrationUnit())) {
                runClaimedArchiveJob(job,lease);
                return;
            }
            int afterId = 0;
            boolean cancelled = false;
            boolean exhausted = false;

            while (processed < plannedTotal) {
                lease.check();
                var observed = migrationJobMapper.findExecutionState(jobId);
                if (!isExecutingJob(observed)) {
                    invalidate.run();
                    return;
                }
                if (Boolean.TRUE.equals(observed.cancelRequested())) {
                    cancelled = true;
                    break;
                }

                int fetchSize = (int) Math.min(JOB_BATCH_SIZE, plannedTotal - processed);
                List<Scan> batch = scanMapper.findPendingMigrationAfterId(
                        afterId,
                        job.getMaxScanId(),
                        job.getScopeValue(),
                        fetchSize
                );
                if (batch.isEmpty()) {
                    exhausted = true;
                    break;
                }

                for (Scan scan : batch) {
                    afterId = Math.max(afterId, scan.getId());
                    var current = migrationJobMapper.findExecutionState(jobId);
                    if (!isExecutingJob(current)) {
                        invalidate.run();
                        return;
                    }
                    if (Boolean.TRUE.equals(current.cancelRequested())) {
                        cancelled = true;
                        break;
                    }

                    OssUploadResult result;
                    try {
                        result = uploader.uploadLoadedScanForJob(scan,lease);
                    } catch (MigrationExecutionFence.Unavailable lost){throw lost;} catch (Exception exception) {
                        logger.error("Migration failed: scanId={}, type={}",scan.getId(),exception.getClass().getSimpleName());
                        result = new OssUploadResult(
                                scan.getId(),
                                "failed",
                                "图片迁移执行失败，请核对任务状态"
                        );
                    }
                    processed++;
                    // Existing job schema tracks attempts and incomplete attempts, not new PUTs.
                    if (!result.getOutcome().settled()) {
                        failed++;
                    }
                }

                long attempts = processed, errors = failed;
                if (!checkpointManualJob(jobId, lease, () -> migrationJobMapper.updateProgress(
                        jobId, attempts, errors, calculateRate(attempts, plannedTotal)))) {
                    invalidate.run();
                    return;
                }
                if (cancelled) {
                    break;
                }
            }

            if (!cancelled && Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId))) {
                cancelled = true;
            }

            long finalTotal = exhausted && processed > 0 && processed < plannedTotal
                    ? processed
                    : plannedTotal;
            String status;
            String errorMessage = null;
            if (cancelled) {
                status = "cancelled";
                errorMessage = "管理员已请求安全取消，未处理记录仍保持待迁移状态";
            } else if (processed == 0 && plannedTotal > 0) {
                status = "failed";
                errorMessage = "未领取到可处理记录，请刷新迁移前检查后重试";
            } else {
                status = failed > 0 ? "completed_with_errors" : "completed";
            }

            settleClaimedJob(job, lease, status, finalTotal, processed, failed, errorMessage);
        } catch (MigrationExecutionFence.Unavailable lost){throw lost;
        } catch (Exception exception) {
            lease.check();
            logger.error("Migration job error: jobId={}, type={}",jobId,exception.getClass().getSimpleName());
            if (!claimed) {
                // A rejected or uncertain claim cannot authorize terminal writes against another worker.
                invalidate.run();
                return;
            }
            boolean cancelled = Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId));
            settleClaimedJob(job, lease, cancelled ? "cancelled" : "failed", plannedTotal, processed, failed,
                    cancelled ? "管理员已请求安全取消，任务异常退出后已停止" : "图片迁移执行失败，请核对任务状态");
        }
    }

    private static long zero(Long value){return value==null?0:value;}

    /** Single coordinator with at most four image workers; seek through the archive index in bounded chunks. The
     * history record is the durable cursor, and one book is open at any time. */
    private void runAutomaticJob(MigrationJob job,MigrationExecutionFence.Lease lease) {
        long id=job.getId(), processed=zero(job.getProcessedCount()), failed=zero(job.getFailedCount());
        long jobImages=zero(job.getProcessedImages()),jobFailures=zero(job.getFailedImages());
        long activeMillis=zero(job.getActiveProcessingMs()),jobBytes=zero(job.getProcessedBytes());
        int round=job.getRetryRound()==null?0:job.getRetryRound();
        int maxRate=job.getMaxImagesPerSecond()==null?0:job.getMaxImagesPerSecond();
        long lastStart=0;
        int workers=concurrency.getAsInt();
        java.util.concurrent.ExecutorService imagePool=workers==1?null:
            java.util.concurrent.Executors.newFixedThreadPool(workers, runnable->new Thread(runnable,"oss-migration-image"));
        var metrics=new MigrationStageMetrics(job);
        int consecutiveFaults=0;
        boolean coordinatorInterrupted=false;
        try {
            if (!confirmedAutoWrite(id, lease, migrationJobMapper.setImageConcurrency(id,workers))) return;
            MigrationArchiveRecord last=migrationJobMapper.latestBookInRound(id,round);
            java.util.ArrayDeque<String> candidates=new java.util.ArrayDeque<>();
            while(true) {
                lease.check();
                var observed=migrationJobMapper.findExecutionState(id);
                if(!isExecutingJob(observed))return;
                if(Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested())){
                    migrationJobMapper.pauseAuto(id,"USER");return;
                }
                MigrationArchiveRecord book;
                if(last!=null&&"paused".equals(last.getStatus())){
                    if (!confirmedAutoWrite(id, lease, migrationJobMapper.resumeBook(last.getId()))) return;
                    book=last;book.setStatus("running");
                } else {
                    if(last!=null&&"running".equals(last.getStatus()))
                        throw new IllegalStateException("未确认的病案执行状态，需要离线恢复");
                    if(candidates.isEmpty()) candidates.addAll(scanMapper.findAutomaticArchivePlan(id,job.getMaxScanId(),round,
                        last==null?null:last.getSjh(),last==null?0:last.getArchiveId(),JOB_BATCH_SIZE));
                    if(candidates.isEmpty()){
                        // A pause arriving while scanning must win over normal completion.
                        lease.check();
                        observed=migrationJobMapper.findExecutionState(id);
                        if(!isExecutingJob(observed))return;
                        if(Boolean.TRUE.equals(observed.pauseRequested())||Boolean.TRUE.equals(observed.cancelRequested())){
                            migrationJobMapper.pauseAuto(id,"USER");return;
                        }
                        Date retry=scanMapper.findNextAutomaticRetry(job.getMaxScanId());
                        long wait=retry==null?0:Math.max(0,retry.getTime()-System.currentTimeMillis());
                        if(retry!=null&&round<AUTO_MAX_RETRY_ROUNDS&&wait<=AUTO_MAX_RETRY_WAIT_MILLIS){
                            if (!confirmedAutoWrite(id, lease, migrationJobMapper.waitForRetry(id,retry))) return;
                            // The one dedicated worker may wait, but checks control flags every <= 500ms.
                            long until=System.nanoTime()+wait*1_000_000L;
                            while(System.nanoTime()<until){
                                lease.check();
                                observed=migrationJobMapper.findExecutionState(id);
                                if(!isExecutingJob(observed))return;
                                if(Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested()))break;
                                try{Thread.sleep(Math.min(500L,Math.max(1L,(until-System.nanoTime())/1_000_000L)));}
                                catch(InterruptedException interrupted){
                                    // No image is in flight while waiting between retry rounds.
                                    // Keep the durable cursor and counters; cancel still wins in pauseAuto.
                                    coordinatorInterrupted=true;
                                    lease.check();
                                    try{migrationJobMapper.pauseAuto(id,"INTERRUPTED");}
                                    catch(RuntimeException uncertain){logger.warn("Automatic task pause requires offline reconciliation");}
                                    return;
                                }
                            }
                            lease.check();
                            if (!confirmedAutoWrite(id, lease, migrationJobMapper.advanceRetryRound(id,round))) return;
                            round++;last=null;candidates.clear();
                            continue;
                        }
                        if (retry != null && !confirmedAutoWrite(id, lease, migrationJobMapper.waitForRetry(id,retry))) return;
                        settleClaimedJob(job, lease, failed>0||retry!=null?"completed_with_errors":"completed",processed,processed,failed,
                            retry==null?null:"仍有延迟重试记录，已达到本轮安全等待或重试上限");
                        return;
                    }
                    String[] entry=candidates.removeFirst().split(":",2);
                    long archiveId=Long.parseLong(entry[0]);String sjh=entry[1];
                    var counts=scanMapper.countArchiveMigrationImages(archiveId,job.getMaxScanId());
                    if (!confirmedAutoWrite(id, lease, migrationJobMapper.beginBook(id, archiveId, sjh,
                            number(counts, "total"), number(counts, "migrated")))) return;
                    book=migrationJobMapper.latestBookInRound(id,round);
                    if(book==null||!Objects.equals(book.getArchiveId(),archiveId)||!"running".equals(book.getStatus()))
                        throw new IllegalStateException("病案领取结果未确认");
                }
                String previous=round>0?migrationJobMapper.previousBookStatus(id,book.getArchiveId(),round):null;
                long images=book.getProcessedImages(),failures=book.getFailedImages(),bytes=book.getMigratedBytes();
                int cursor=0;String pauseReason=null;boolean stopped=false;
                // After a crash, a scan commit may have succeeded before history counters were checkpointed.
                // Recount authoritative image rows before resuming; do not invent lost attempt/byte metrics.
                var currentCounts=scanMapper.countArchiveMigrationImages(book.getArchiveId(),job.getMaxScanId());
                long total=number(currentCounts,"total"),migrated=number(currentCounts,"migrated");
                if (!checkpoint(lease, new MigrationJobMapper.BookCheckpoint(
                        id, book.getId(), total, migrated, images, failures, bytes, "running",
                        jobImages, jobFailures, processed, failed, activeMillis, jobBytes, metrics))) return;
                while(Objects.equals(book.getSjh(),scanMapper.findMigrationArchiveSjh(book.getArchiveId()))) {
                    observed=migrationJobMapper.findExecutionState(id);
                    if(!isExecutingJob(observed))return;
                    if(Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested())){
                        stopped=true;break;
                    }
                    var batch=scanMapper.findPendingMigrationInArchive(book.getArchiveId(),book.getSjh(),cursor,
                        job.getMaxScanId(),JOB_BATCH_SIZE);
                    if(batch.isEmpty())break;
                    int dirty=0;
                    long lastUpdate=System.nanoTime();
                    for(int offset=0;offset<batch.size()&&!stopped;){
                        long waveStart=System.nanoTime();
                        var pending=new java.util.ArrayList<java.util.concurrent.Future<ImageAttempt>>(workers);
                        Exception dispatchFailure=null;
                        boolean executionLost=false;
                        if(!diskHeadroom.test(workers)){
                            pauseReason="DISK_SPACE";stopped=true;break;
                        }
                        try{
                            for(int slot=0;slot<workers&&offset<batch.size();slot++){
                                lease.check();
                                observed=migrationJobMapper.findExecutionState(id);
                                if(!isExecutingJob(observed)){executionLost=true;break;}
                                if(Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested())){
                                    stopped=true;break;
                                }
                                long waited=0;
                                if(maxRate>0&&lastStart!=0){
                                    long waitStart=System.nanoTime();
                                    long permitted=lastStart+1_000_000_000L/maxRate;
                                    while(System.nanoTime()<permitted){
                                        Thread.sleep(Math.min(100L,Math.max(1L,(permitted-System.nanoTime())/1_000_000L)));
                                        lease.check();
                                observed=migrationJobMapper.findExecutionState(id);
                                        if(!isExecutingJob(observed)){executionLost=true;break;}
                                        if(Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested())){
                                            stopped=true;break;
                                        }
                                    }
                                    waited=System.nanoTime()-waitStart;
                                    if(stopped||executionLost)break;
                                }
                                // Recheck immediately before admitting another image.
                                lease.check();
                                observed=migrationJobMapper.findExecutionState(id);
                                if(!isExecutingJob(observed)){executionLost=true;break;}
                                if(Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested())){
                                    stopped=true;break;
                                }
                                if(!Objects.equals(book.getSjh(),scanMapper.findMigrationArchiveSjh(book.getArchiveId()))){
                                    // Finish the old wave, then settle the changed book as incomplete.
                                    offset=batch.size();break;
                                }
                                lastStart=System.nanoTime();
                                metrics.rateWaitNanos+=waited;
                                Scan scan=batch.get(offset++);
                                cursor=scan.getId();
                                if(imagePool==null)pending.add(java.util.concurrent.CompletableFuture.completedFuture(processImage(scan,lease)));
                                else pending.add(imagePool.submit(()->processImage(scan,lease)));
                            }
                        }catch(Exception error){dispatchFailure=error;}
                        // Never publish paused/failed/completed or return while a submitted image can still write.
                        var drained=drainImages(pending);
                        // 先记住中断，即使围栏检查或进度写入提前退出，仍在排空和清理后恢复。
                        coordinatorInterrupted |= drained.interrupted() || dispatchFailure instanceof InterruptedException;
                        lease.check();
                        activeMillis+=pending.isEmpty()?0:Math.max(1,(System.nanoTime()-waveStart)/1_000_000L);
                        if(executionLost)return;
                        for(ImageAttempt attempt:drained.results()){
                            metrics.merge(attempt.metrics());
                            if(attempt.error()!=null){
                                pauseReason=strongerPause(pauseReason,"UNCERTAIN_WRITE");
                                continue;
                            }
                            Scan scan=attempt.scan();
                            OssUploadResult result=attempt.result();
                            images++;jobImages++;dirty++;
                            boolean success="success".equals(result.getStatus());
                            boolean already="skipped".equals(result.getStatus())&&trimToNull(result.getOssUrl())!=null;
                            if(success||already){
                                consecutiveFaults=0;
                                migrated=Math.min(total,migrated+1);
                                if(success){long count=zero(result.getFileSize());bytes+=count;jobBytes+=count;}
                            }else{
                                failures++;jobFailures++;
                                Scan latest=scanMapper.findById(scan.getId());
                                String code=latest==null?null:latest.getMigrationErrorCode();
                                if(latest==null||"migrating".equals(latest.getMigrationStatus())||code==null)pauseReason=strongerPause(pauseReason,"UNCERTAIN_WRITE");
                                else if("SOURCE_OR_OSS_PERMISSION".equals(code))pauseReason=strongerPause(pauseReason,"PERMISSION");
                                else if("LOCAL_TEMP_UNSAFE".equals(code))pauseReason=strongerPause(pauseReason,"TEMP_UNSAFE");
                                else if("LOCAL_DISK_SPACE".equals(code))pauseReason=strongerPause(pauseReason,"DISK_SPACE");
                                else if("OSS_STORED_INTEGRITY".equals(code))pauseReason=strongerPause(pauseReason,"STORED_INTEGRITY");
                                else if("OSS_CONDITIONAL_WRITE_REJECTED".equals(code))pauseReason=strongerPause(pauseReason,"CONDITIONAL_WRITE_REJECTED");
                                else if(code.startsWith("SOURCE_OR_OSS_")||Set.of("SOURCE_EMPTY","SOURCE_LENGTH_MISMATCH","SOURCE_FORMAT_MISMATCH").contains(code)){
                                    if(++consecutiveFaults>=5)pauseReason=strongerPause(pauseReason,"REPEATED_IO");
                                }
                                else consecutiveFaults=0;
                            }
                        }
                        if(dispatchFailure!=null||drained.interrupted()||drained.unconfirmed()){
                            pauseReason=strongerPause(pauseReason,"UNCERTAIN_WRITE");stopped=true;
                        }
                        if(dirty>=10||pauseReason!=null||System.nanoTime()-lastUpdate>=2_000_000_000L){
                            if (!checkpoint(lease, new MigrationJobMapper.BookCheckpoint(
                                    id, book.getId(), total, migrated, images, failures, bytes, "running",
                                    jobImages, jobFailures, processed, failed, activeMillis, jobBytes, metrics))) return;
                            dirty=0;lastUpdate=System.nanoTime();
                        }
                        if(pauseReason!=null)stopped=true;
                    }
                    var counts=scanMapper.countArchiveMigrationImages(book.getArchiveId(),job.getMaxScanId());
                    total=number(counts,"total");migrated=number(counts,"migrated");
                    if (!checkpoint(lease, new MigrationJobMapper.BookCheckpoint(
                            id, book.getId(), total, migrated, images, failures, bytes, "running",
                            jobImages, jobFailures, processed, failed, activeMillis, jobBytes, metrics))) return;
                    if(stopped)break;
                }
                lease.check();
                observed=migrationJobMapper.findExecutionState(id);
                if(!isExecutingJob(observed))return;
                if(stopped||Boolean.TRUE.equals(observed.cancelRequested())||Boolean.TRUE.equals(observed.pauseRequested())){
                    migrationJobMapper.pauseAuto(id,pauseReason==null?"USER":pauseReason);return;
                }
                var counts=scanMapper.countArchiveMigrationImages(book.getArchiveId(),job.getMaxScanId());
                total=number(counts,"total");migrated=number(counts,"migrated");
                boolean complete=total>0&&migrated==total&&Objects.equals(book.getSjh(),scanMapper.findMigrationArchiveSjh(book.getArchiveId()));
                // Retry attempts add a new immutable history row, not a duplicate distinct-book count.
                if(previous==null){processed++;if(!complete)failed++;}
                else if("completed".equals(previous)&&!complete)failed++;
                else if(!"completed".equals(previous)&&complete)failed=Math.max(0,failed-1);
                String state=complete?"completed":migrated>0?"partial":"failed";
                if (!checkpoint(lease, new MigrationJobMapper.BookCheckpoint(
                        id, book.getId(), total, migrated, images, failures, bytes, state,
                        jobImages, jobFailures, processed, failed, activeMillis, jobBytes, metrics))) return;
                last=migrationJobMapper.latestBookInRound(id,round);
            }
        }catch(MigrationExecutionFence.Unavailable lost){throw lost;
        }catch(Exception error){
            lease.check();
            if(error instanceof InterruptedException)Thread.currentThread().interrupt();
            logger.error("Automatic migration stopped: jobId={},type={}",id,error.getClass().getSimpleName());
            // Do not release an uncertain image claim; use the existing offline recovery fence.
            try{migrationJobMapper.failAutomaticJob(id);}catch(RuntimeException ignored){logger.warn("Automatic task outcome requires offline reconciliation");}
        }finally{
            if(imagePool!=null){
                // Also drain on exceptional coordinator exit (e.g. an Error while dispatching).
                // Closing the execution lease before a worker exits would permit another writer.
                imagePool.shutdown();
                while(!imagePool.isTerminated()){
                    try{imagePool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS);}
                    catch(InterruptedException ignored){coordinatorInterrupted=true;}
                }
            }
            if(coordinatorInterrupted)Thread.currentThread().interrupt();
            archiveHistory.invalidate();
            invalidate.run();
        }
    }

    private boolean checkpoint(MigrationExecutionFence.Lease lease, MigrationJobMapper.BookCheckpoint progress) {
        // 写入 CTE 可能已更新单本历史，而外层任务 UPDATE 命中零行。只在此短事务内
        // 同时确认两者，先回滚未确认的历史，再按最新控制请求暂停或取消。
        int updated = checkpoints.execute(tx -> {
            int rows = migrationJobMapper.updateAutoBook(progress);
            if (rows != 1) tx.setRollbackOnly();
            return rows;
        });
        return confirmedAutoWrite(progress.jobId(), lease, updated);
    }

    // 不能跳过未登记的病案，也不能无界重试同一条条件更新。此处均已排空在途图片。
    private boolean confirmedAutoWrite(long id, MigrationExecutionFence.Lease lease, int updated) {
        if (updated == 1) return true;
        pauseAfterRejectedWrite(id, lease);
        return false;
    }

    private void pauseAfterRejectedWrite(long id, MigrationExecutionFence.Lease lease) {
        lease.check();
        var state = migrationJobMapper.findExecutionState(id);
        if (isExecutingJob(state)) {
            boolean requested = Boolean.TRUE.equals(state.pauseRequested()) || Boolean.TRUE.equals(state.cancelRequested());
            if (!requested) logger.warn("Automatic migration progress not confirmed: jobId={}", id);
            migrationJobMapper.pauseAuto(id, requested ? "USER" : "UNCERTAIN_WRITE");
        }
    }

    private record ImageAttempt(Scan scan,OssUploadResult result,MigrationStageMetrics metrics,Exception error){}
    private record DrainedImages(List<ImageAttempt> results,boolean interrupted,boolean unconfirmed){}

    private ImageAttempt processImage(Scan scan,MigrationExecutionFence.Lease lease){
        var delta=new MigrationStageMetrics();
        try{
            var result=uploader.uploadLoadedScanInternal(scan.getId(),scan,false,delta,lease);
            delta.observedAttempts++;
            return new ImageAttempt(scan,result,delta,null);
        }catch(Exception error){return new ImageAttempt(scan,null,delta,error);}
    }

    /** Drain without cancel(true): an interrupted Future is not evidence that its remote PUT ended. */
    private static DrainedImages drainImages(List<java.util.concurrent.Future<ImageAttempt>> pending){
        var results=new ArrayList<ImageAttempt>();
        boolean interrupted=false,unconfirmed=false;
        for(var future:pending){
            for(;;){
                try{results.add(future.get());break;}
                catch(InterruptedException ignored){interrupted=true;}
                catch(java.util.concurrent.ExecutionException error){unconfirmed=true;break;}
            }
        }
        return new DrainedImages(results,interrupted,unconfirmed);
    }

    private static String strongerPause(String existing,String next){
        if("UNCERTAIN_WRITE".equals(existing)||"UNCERTAIN_WRITE".equals(next))return "UNCERTAIN_WRITE";
        if(existing==null||"REPEATED_IO".equals(existing))return next;
        return existing;
    }

    private boolean checkpointManualArchive(MigrationExecutionFence.Lease lease, long id, long processed,
            long failed, long total, String sjh, long imageTotal, long migrated, long attempts, long errors) {
        return checkpointManualJob(id, lease, () -> migrationJobMapper.updateArchiveProgress(
                id, processed, failed, calculateRate(processed, total), sjh, imageTotal, migrated, attempts, errors));
    }

    private boolean checkpointManualJob(long id, MigrationExecutionFence.Lease lease, IntSupplier write) {
        lease.check();
        try {
            if (write.getAsInt() == 1) return true;
        } catch (RuntimeException uncertain) {
            logger.warn("Migration progress acknowledgement unknown: jobId={}, type={}", id, uncertain.getClass().getSimpleName());
        }
        stopUnconfirmedManualJob(id, lease);
        return false;
    }

    // 手工任务没有自动续跑游标。只终止本次仍持有的活动任务，不把内存计数重写到数据库。
    private void stopUnconfirmedManualJob(long id, MigrationExecutionFence.Lease lease) {
        try {
            lease.check();
            if (!isExecutingJob(migrationJobMapper.findExecutionState(id))) return;
            lease.check();
            if (migrationJobMapper.failManualJob(id) != 1) {
                logger.warn("Manual migration stop not confirmed: jobId={}", id);
            }
        } catch (MigrationExecutionFence.Unavailable lost) {
            throw lost;
        } catch (RuntimeException unavailable) {
            logger.warn("Manual migration requires offline reconciliation: jobId={}, type={}", id, unavailable.getClass().getSimpleName());
        }
    }

    /** Each planned archive is visited once; only individual image writes are committed.
     * The complete count is based on actual durable image references, not attempts. */
    private void runClaimedArchiveJob(MigrationJob job,MigrationExecutionFence.Lease lease) {
        long id = job.getId(), total = job.getTotalCount(), processed = 0, failed = 0;
        long processedImages = 0, failedImages = 0;
        String currentSjh = null;
        long imageTotal = 0, imageMigrated = 0;
        try {
            boolean cancelled = false;
            String[] plan = job.getArchivePlan().split(",");
            if (plan.length != total || plan.length > 1000) throw new IllegalStateException("逐本迁移计划无效");
            for (String entry : plan) {
                lease.check();
                var observed = migrationJobMapper.findExecutionState(id);
                if (!isExecutingJob(observed)) return;
                if (Boolean.TRUE.equals(observed.cancelRequested())) { cancelled = true; break; }
                String[] planned = entry.split(":", 2);
                long archiveId = Long.parseLong(planned[0]);
                currentSjh = planned[1];
                Map<String,Object> counts = scanMapper.countArchiveMigrationImages(archiveId, job.getMaxScanId());
                imageTotal = number(counts, "total"); imageMigrated = number(counts, "migrated");
                if (!checkpointManualArchive(lease, id, processed, failed, total, currentSjh,
                        imageTotal, imageMigrated, processedImages, failedImages)) return;
                int cursor = 0;
                if (currentSjh.trim().matches("[0-9]{4,64}") && Objects.equals(currentSjh, scanMapper.findMigrationArchiveSjh(archiveId))) {
                    while (true) {
                        observed = migrationJobMapper.findExecutionState(id);
                        if (!isExecutingJob(observed)) return;
                        if (Boolean.TRUE.equals(observed.cancelRequested())) { cancelled = true; break; }
                        List<Scan> batch = scanMapper.findPendingMigrationInArchive(archiveId, currentSjh, cursor,
                                job.getMaxScanId(), JOB_BATCH_SIZE);
                        if (batch.isEmpty()) break;
                        for (Scan scan : batch) {
                            observed = migrationJobMapper.findExecutionState(id);
                            if (!isExecutingJob(observed)) return;
                            if (Boolean.TRUE.equals(observed.cancelRequested())) { cancelled = true; break; }
                            cursor = scan.getId();
                            try {
                                var result = uploader.uploadLoadedScanForJob(scan,lease);
                                if (!"success".equals(result.getStatus()) && !("skipped".equals(result.getStatus()) && result.getOssUrl() != null && !result.getOssUrl().isBlank())) failedImages++;
                            } catch (MigrationExecutionFence.Unavailable lost){throw lost;} catch (Exception error) {
                                failedImages++;
                                logger.warn("Archive migration image failed: scanId={}, type={}", scan.getId(), error.getClass().getSimpleName());
                            }
                            processedImages++;
                        }
                        lease.check();
                        counts = scanMapper.countArchiveMigrationImages(archiveId, job.getMaxScanId());
                        imageTotal = number(counts,"total"); imageMigrated = number(counts,"migrated");
                        if (!checkpointManualArchive(lease, id, processed, failed, total, currentSjh,
                                imageTotal, imageMigrated, processedImages, failedImages)) return;
                        if (cancelled) break;
                    }
                }
                if (cancelled) break;
                counts = scanMapper.countArchiveMigrationImages(archiveId, job.getMaxScanId());
                imageTotal = number(counts,"total"); imageMigrated = number(counts,"migrated");
                // Empty/deleted archives and partial books are not reported as completed.
                processed++;
                if (imageTotal == 0 || imageMigrated != imageTotal
                        || !Objects.equals(currentSjh, scanMapper.findMigrationArchiveSjh(archiveId))) failed++;
                if (!checkpointManualArchive(lease, id, processed, failed, total, currentSjh,
                        imageTotal, imageMigrated, processedImages, failedImages)) return;
            }
            cancelled |= Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(id));
            settleClaimedJob(job, lease, cancelled ? "cancelled" : failed > 0 ? "completed_with_errors" : "completed",
                    total, processed, failed, cancelled ? "已安全取消；下次从仍可领取的病案继续" :
                            failed > 0 ? "部分病案尚有未迁移图片，请核对等待重试、永久失败或编号异常" : null);
        } catch (MigrationExecutionFence.Unavailable lost){throw lost;
        } catch (Exception error) {
            lease.check();
            logger.error("Archive migration job failed: jobId={}, type={}", id, error.getClass().getSimpleName());
            // The archive counter only includes books already settled. Do not replay uncertain uploads.
            settleClaimedJob(job, lease, "failed", total, processed, failed, "逐本迁移执行失败，请核对任务状态");
        } finally { invalidate.run(); }
    }

    /** A completion request is not a completion fact. Read back the durable terminal row;
     * never retry a terminal write merely because its acknowledgement was lost. */
    private void settleClaimedJob(MigrationJob job, MigrationExecutionFence.Lease lease, String status,
                                  long total, long processed, long failed, String errorMessage) {
        Long jobId = job.getId();
        lease.check();
        try {
            boolean rejected = false;
            try {
                rejected = migrationJobMapper.complete(jobId, status, total, processed, failed,
                        calculateRate(processed, total), errorMessage, new Date()) != 1;
            } catch (RuntimeException uncertain) {
                logger.warn("Migration terminal acknowledgement unknown: jobId={}, type={}", jobId, uncertain.getClass().getSimpleName());
            }
            if (rejected) {
                if ("auto".equals(job.getMode())) pauseAfterRejectedWrite(jobId, lease);
                else stopUnconfirmedManualJob(jobId, lease);
                return;
            }
            MigrationJob current = migrationJobMapper.findById(jobId);
            if (current != null && current.getCompletedAt() != null
                    && (status.equals(current.getStatus()) || ("cancelled".equals(current.getStatus()) && Boolean.TRUE.equals(current.getCancelRequested())))
                    && Objects.equals(current.getTotalCount(), total)
                    && Objects.equals(current.getProcessedCount(), processed)
                    && Objects.equals(current.getFailedCount(), failed)) {
                logger.info("Migration job {} finished: status={}, processed={}, failed={}",
                        jobId, current.getStatus(), current.getProcessedCount(), current.getFailedCount());
            } else {
                logger.warn("Migration terminal outcome not confirmed: jobId={}", jobId);
                // 只处理仍由本执行器持有的活动任务。回执丢失时不重放完成写入。
                if ("auto".equals(job.getMode())) pauseAfterRejectedWrite(jobId, lease);
                else stopUnconfirmedManualJob(jobId, lease);
            }
        } catch (MigrationExecutionFence.Unavailable lost) {
            throw lost;
        } catch (RuntimeException unavailable) {
            logger.warn("Migration terminal outcome unavailable: jobId={}, type={}", jobId, unavailable.getClass().getSimpleName());
        } finally {
            invalidate.run();
        }
    }

    private boolean isExecutingJob(MigrationJobMapper.ExecutionState job) {
        return job != null && ("running".equals(job.status()) || "cancelling".equals(job.status()));
    }

    private void cancelUnstartedJob(Long jobId) {
        if (migrationJobMapper.cancelUnstarted(jobId, new Date()) == 1) {
            invalidate.run();
        }
    }

    private BigDecimal calculateRate(long processed, long total) {
        if (total <= 0) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(processed * 100.0 / total)
                .setScale(2, RoundingMode.HALF_UP);
    }
}
