package com.weepwood.imgapi.mapper;

import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.MigrationArchiveRecord;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;

public interface MigrationJobMapper {

    @Select("select * from migration_job order by created_at desc limit #{size} offset #{offset}")
    List<MigrationJob> findAllPaginated(@Param("offset") int offset, @Param("size") int size);

    @Select("select count(*) from migration_job")
    int countAll();

    // 每次上传前仍重新读取控制状态，避免反复传输逐本计划和历史进度。
    record ExecutionState(String status, Boolean cancelRequested, Boolean pauseRequested) {}

    @Select("select status, cancel_requested, pause_requested from migration_job where id = #{id}")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    ExecutionState findExecutionState(@Param("id") Long id);

    @Select("select * from migration_job where id = #{id}")
    MigrationJob findById(@Param("id") Long id);

    @Select("select * from migration_job where status in ('running', 'pending', 'cancelling', 'paused') " +
            "order by created_at desc limit 1")
    MigrationJob findLatestActive();

    @Insert("insert into migration_job (status, mode, scope_value, requested_count, max_scan_id, migration_unit, archive_plan, min_sjh, max_sjh, processed_images, failed_images, max_images_per_second, " +
            "cancel_requested, total_count, processed_count, failed_count, rate, created_by, started_at, created_at, updated_at) " +
            "values (#{status}, #{mode}, #{scopeValue}, #{requestedCount}, #{maxScanId}, COALESCE(#{migrationUnit,jdbcType=VARCHAR}, 'scan'), #{archivePlan,jdbcType=VARCHAR}, #{minSjh,jdbcType=VARCHAR}, #{maxSjh,jdbcType=VARCHAR}, #{processedImages,jdbcType=BIGINT}, #{failedImages,jdbcType=BIGINT}, COALESCE(#{maxImagesPerSecond,jdbcType=INTEGER},0), " +
            "#{cancelRequested}, #{totalCount}, #{processedCount}, #{failedCount}, #{rate}, #{createdBy}, #{startedAt}, NOW(), NOW())")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(MigrationJob job);

    @Update("update migration_job set status = 'running', started_at = COALESCE(started_at, #{startedAt}), updated_at = NOW() " +
            "where id = #{id} and status = 'pending' and cancel_requested = false")
    int markRunning(@Param("id") Long id, @Param("startedAt") Date startedAt);

    @Update("UPDATE app.migration_job SET image_concurrency=#{workers},updated_at=statement_timestamp() WHERE id=#{id} AND mode='auto' AND status IN ('running','cancelling')")
    int setImageConcurrency(@Param("id") long id,@Param("workers") int workers);

    @Update("update migration_job set processed_count = #{processedCount}, failed_count = #{failedCount}, " +
            "rate = #{rate}, updated_at = NOW() where id = #{id} and status in ('running', 'cancelling')")
    int updateProgress(@Param("id") Long id,
                       @Param("processedCount") long processedCount,
                       @Param("failedCount") long failedCount,
                       @Param("rate") BigDecimal rate);

    @Update("""
        UPDATE app.migration_job SET processed_count=#{processed}, failed_count=#{failed}, rate=#{rate},
            current_archive_sjh=#{sjh,jdbcType=VARCHAR}, current_archive_total=#{totalImages},
            current_archive_migrated=#{migratedImages}, processed_images=#{processedImages},
            failed_images=#{failedImages}, updated_at=NOW()
        WHERE id=#{id} AND migration_unit='archive' AND status IN ('running','cancelling')
        """)
    int updateArchiveProgress(@Param("id") Long id, @Param("processed") long processed,
        @Param("failed") long failed, @Param("rate") BigDecimal rate, @Param("sjh") String sjh,
        @Param("totalImages") long totalImages, @Param("migratedImages") long migratedImages,
        @Param("processedImages") long processedImages, @Param("failedImages") long failedImages);

    @Update("update migration_job set " +
            "status = CASE WHEN cancel_requested THEN 'cancelled' ELSE #{status} END, " +
            "total_count = #{totalCount}, processed_count = #{processedCount}, " +
            "failed_count = #{failedCount}, rate = #{rate}, " +
            "error_message = CASE WHEN cancel_requested " +
            "THEN COALESCE(NULLIF(#{errorMessage}, ''), '管理员已请求安全取消，任务已停止') " +
            "ELSE #{errorMessage} END, pause_requested=false,pause_reason=NULL,next_retry_at=CASE WHEN mode='auto' AND NOT cancel_requested AND #{status}='completed_with_errors' THEN next_retry_at ELSE NULL END,completed_at = #{completedAt}, updated_at = NOW() " +
            "where id = #{id} and status in ('pending', 'running', 'cancelling') " +
            // 暂停请求与完成竞争同一行。已经接受的暂停交回执行器处理，取消仍优先。
            "and not (mode='auto' and pause_requested and not cancel_requested)")
    int complete(@Param("id") Long id,
                 @Param("status") String status,
                 @Param("totalCount") long totalCount,
                 @Param("processedCount") long processedCount,
                 @Param("failedCount") long failedCount,
                 @Param("rate") BigDecimal rate,
                 @Param("errorMessage") String errorMessage,
                 @Param("completedAt") Date completedAt);

    @Update("update migration_job set cancel_requested = true, status = 'cancelling', updated_at = NOW() " +
            "where id = #{id} and status in ('pending', 'running')")
    int requestCancel(@Param("id") Long id);

    // Only a task that has never been started may be settled without worker ownership.
    @Update("update migration_job set status = 'cancelled', completed_at = #{completedAt}, updated_at = NOW(), " +
            "error_message = '管理员已请求安全取消，任务尚未开始' " +
            "where id = #{id} and status in ('pending', 'cancelling') and cancel_requested = true and started_at is null")
    int cancelUnstarted(@Param("id") Long id, @Param("completedAt") Date completedAt);

    @Select("select cancel_requested from migration_job where id = #{id}")
    Boolean isCancelRequested(@Param("id") Long id);

    // Called only under explicit exclusive offline maintenance with every old worker stopped.
    @Update("""
        UPDATE app.migration_job SET status='paused',pause_requested=false,pause_reason='OFFLINE_RECOVERY',
          next_retry_at=NULL,completed_at=NULL,updated_at=statement_timestamp()
        WHERE mode='auto' AND status IN ('pending','running') AND NOT cancel_requested
        """)
    int pauseInterruptedAutomaticJobs();

    @Update("""
        UPDATE app.migration_archive_record h SET status='paused',updated_at=statement_timestamp()
        WHERE h.status='running' AND EXISTS(
          SELECT 1 FROM app.migration_job j WHERE j.id=h.job_id AND j.mode='auto'
          AND j.status='paused' AND j.pause_reason='OFFLINE_RECOVERY')
        """)
    int pauseRecoveredAutomaticBooks();

    @Update("update migration_job set status = 'interrupted', next_retry_at=NULL, completed_at = NOW(), " +
            "error_message = COALESCE(error_message, '应用重启导致任务中断，可重新创建迁移任务继续处理'), updated_at = NOW() " +
            "where status in ('pending', 'running', 'cancelling')")
    int interruptActiveJobs();

    @Update("UPDATE app.migration_job SET pause_requested=true,pause_reason='USER',updated_at=NOW() WHERE id=#{id} AND mode='auto' AND status='running' AND NOT cancel_requested AND NOT pause_requested")
    int requestPause(@Param("id") long id);

    @Update("UPDATE app.migration_job SET status='pending',pause_requested=false,pause_reason=NULL,next_retry_at=NULL,updated_at=NOW() WHERE id=#{id} AND mode='auto' AND status='paused' AND NOT cancel_requested")
    int resumeAuto(@Param("id") long id);

    @Update("UPDATE app.migration_job SET status='paused',pause_reason='EXECUTOR_BUSY',updated_at=NOW() WHERE id=#{id} AND mode='auto' AND status='pending' AND NOT cancel_requested")
    int restorePaused(@Param("id") long id);

    @Select("SELECT EXISTS(SELECT 1 FROM app.mr_scan WHERE migration_status='migrating')")
    boolean hasUnsettledImageClaims();

    @Select("SELECT EXISTS(SELECT 1 FROM app.migration_job WHERE status IN ('pending','running','cancelling'))")
    boolean hasInterruptedWorkRemaining();

    @Update("""
        WITH stopped AS (
          UPDATE app.migration_job SET status=CASE WHEN status IN ('paused','pending') THEN 'cancelled' ELSE 'cancelling' END,
            cancel_requested=true,pause_requested=false,pause_reason=NULL,next_retry_at=NULL,
            completed_at=CASE WHEN status IN ('paused','pending') THEN NOW() ELSE NULL END,updated_at=NOW()
          WHERE id=#{id} AND mode='auto' AND status IN ('paused','pending','running','cancelling') RETURNING id,status
        )
        UPDATE app.migration_archive_record SET status='cancelled',ended_at=NOW(),updated_at=NOW()
        WHERE job_id IN (SELECT id FROM stopped WHERE status='cancelled') AND status IN ('running','paused')
        """)
    int requestAutoStop(@Param("id") long id);

    @Select("SELECT * FROM app.migration_archive_record WHERE job_id=#{id} ORDER BY id DESC LIMIT 1")
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    MigrationArchiveRecord latestBook(@Param("id") long id);

    @Select("SELECT * FROM app.migration_archive_record WHERE job_id=#{id} AND retry_round=#{round} ORDER BY id DESC LIMIT 1")
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    MigrationArchiveRecord latestBookInRound(@Param("id") long id,@Param("round") int round);

    @Select("SELECT status FROM app.migration_archive_record WHERE job_id=#{id} AND archive_id=#{archiveId} AND retry_round<#{round} ORDER BY retry_round DESC LIMIT 1")
    String previousBookStatus(@Param("id") long id,@Param("archiveId") long archiveId,@Param("round") int round);

    @Update("UPDATE app.migration_job SET next_retry_at=#{at,jdbcType=TIMESTAMP},updated_at=statement_timestamp() WHERE id=#{id} AND mode='auto' AND status='running' AND NOT cancel_requested AND NOT pause_requested")
    int waitForRetry(@Param("id") long id,@Param("at") Date at);

    @Update("UPDATE app.migration_job SET retry_round=retry_round+1,next_retry_at=NULL,updated_at=statement_timestamp() WHERE id=#{id} AND mode='auto' AND status='running' AND retry_round=#{round} AND retry_round<3 AND NOT cancel_requested AND NOT pause_requested")
    int advanceRetryRound(@Param("id") long id,@Param("round") int round);

    @Insert("""
        INSERT INTO app.migration_archive_record(job_id,archive_id,sjh,bah,total_count,migrated_count,initial_migrated_count,retry_round)
        SELECT j.id,#{archiveId},#{sjh},a.bah,#{total},#{migrated},#{migrated},j.retry_round
        FROM app.migration_job j LEFT JOIN app.mr_archive a ON a.id=#{archiveId}
        WHERE j.id=#{jobId} AND j.status='running' AND NOT j.cancel_requested AND NOT j.pause_requested
        """)
    int beginBook(@Param("jobId") long jobId,@Param("archiveId") long archiveId,@Param("sjh") String sjh,
        @Param("total") long total,@Param("migrated") long migrated);

    @Update("""
        UPDATE app.migration_archive_record h SET status='running',updated_at=NOW()
        WHERE h.id=#{recordId} AND h.status='paused' AND EXISTS(
          SELECT 1 FROM app.migration_job j WHERE j.id=h.job_id AND j.status='running' AND NOT j.cancel_requested AND NOT j.pause_requested)
        """)
    int resumeBook(@Param("recordId") long recordId);

    record BookCheckpoint(long jobId, long recordId, long total, long migrated, long images, long failures,
                          long bytes, String bookStatus, long jobImages, long jobFailures, long processed,
                          long failed, long activeMillis, long jobBytes,
                          com.weepwood.imgapi.service.impl.MigrationStageMetrics metrics) {}

    // 由执行器在检查点事务内校验外层更新行数。
    @Update("""
        WITH changed AS (
          UPDATE app.migration_archive_record h SET total_count=#{total},migrated_count=#{migrated},
            processed_images=#{images},failed_images=#{failures},migrated_bytes=#{bytes},status=#{bookStatus},
            ended_at=CASE WHEN #{bookStatus} IN ('running','paused') THEN NULL ELSE statement_timestamp() END,
            completed_at=CASE WHEN #{bookStatus}='completed' THEN statement_timestamp() ELSE NULL END,updated_at=statement_timestamp()
          WHERE h.id=#{recordId} AND h.job_id=#{jobId} AND h.status='running'
            AND EXISTS(SELECT 1 FROM app.migration_job j WHERE j.id=h.job_id AND j.status IN ('running','cancelling'))
          RETURNING sjh
        )
        UPDATE app.migration_job j SET current_archive_sjh=changed.sjh,current_archive_total=#{total},
          current_archive_migrated=#{migrated},processed_images=#{jobImages},failed_images=#{jobFailures},
          processed_count=#{processed},failed_count=#{failed},active_processing_ms=#{activeMillis},processed_bytes=#{jobBytes},
          observed_attempts=#{metrics.observedAttempts},
          source_read_nanos=#{metrics.sourceReadNanos},
          source_bytes=#{metrics.sourceBytes},
          object_check_nanos=#{metrics.objectCheckNanos},
          put_nanos=#{metrics.putNanos},
          put_requested_bytes=#{metrics.putRequestedBytes},
          put_confirmed_bytes=#{metrics.putConfirmedBytes},
          reused_bytes=#{metrics.reusedBytes},
          database_nanos=#{metrics.databaseNanos},
          rate_wait_nanos=#{metrics.rateWaitNanos},updated_at=statement_timestamp()
        FROM changed WHERE j.id=#{jobId} AND j.status IN ('running','cancelling')
        """)
    int updateAutoBook(BookCheckpoint progress);

    @Update("""
        WITH stopped AS (
          UPDATE app.migration_job SET status=CASE WHEN cancel_requested THEN 'cancelled' ELSE 'paused' END,
            pause_requested=false,next_retry_at=NULL,pause_reason=CASE WHEN cancel_requested THEN NULL ELSE #{reason} END,
            completed_at=CASE WHEN cancel_requested THEN NOW() ELSE NULL END,updated_at=NOW()
          WHERE id=#{id} AND status IN ('running','cancelling') AND mode='auto' RETURNING id,status
        )
        UPDATE app.migration_archive_record h SET status=CASE WHEN stopped.status='cancelled' THEN 'cancelled' ELSE 'paused' END,
          ended_at=CASE WHEN stopped.status='cancelled' THEN NOW() ELSE NULL END,updated_at=NOW()
        FROM stopped WHERE h.job_id=stopped.id AND h.status IN ('running','paused')
        """)
    int pauseAuto(@Param("id") long id,@Param("reason") String reason);

    // 取消和异常收口竞争同一行。保留数据库已经确认的计数、图片领取和逐本进度。
    @Update("""
        UPDATE app.migration_job SET status=CASE WHEN cancel_requested THEN 'cancelled' ELSE 'failed' END,
            error_message='迁移已停止，进度未确认，请核对在途记录', completed_at=statement_timestamp(),
            updated_at=statement_timestamp()
        WHERE id=#{id} AND mode<>'auto' AND status IN ('running','cancelling')
          AND started_at IS NOT NULL AND completed_at IS NULL
        """)
    int failManualJob(@Param("id") long id);

    // Preserve the last confirmed counters when a database acknowledgement is uncertain.
    @Update("""
        WITH stopped AS (
          UPDATE app.migration_job SET status=CASE WHEN cancel_requested THEN 'cancelled' ELSE 'failed' END,
            pause_requested=false,pause_reason=NULL,next_retry_at=NULL,error_message='自动迁移异常停止，需核对在途领取',
            completed_at=NOW(),updated_at=NOW()
          WHERE id=#{id} AND mode='auto' AND status IN ('running','cancelling') RETURNING id,status
        )
        UPDATE app.migration_archive_record h SET status=CASE WHEN stopped.status='cancelled' THEN 'cancelled' ELSE 'interrupted' END,
          ended_at=statement_timestamp(),updated_at=statement_timestamp()
        FROM stopped WHERE h.job_id=stopped.id AND h.status IN ('running','paused')
        """)
    int failAutomaticJob(@Param("id") long id);

    @Update("""
        UPDATE app.migration_archive_record h SET status='interrupted',ended_at=NOW(),updated_at=NOW()
        WHERE h.status IN ('running','paused') AND EXISTS(
          SELECT 1 FROM app.migration_job j WHERE j.id=h.job_id AND j.status IN ('interrupted','failed','cancelled'))
        """)
    int settleOrphanBooks();

    @Select("SELECT * FROM app.migration_archive_record WHERE id=#{id}")
    MigrationArchiveRecord findBook(@Param("id") long id);

    @Select("""
        SELECT d.day::date::text AS day,COALESCE(c.completed,0) AS completed
        FROM generate_series(CURRENT_DATE-6,CURRENT_DATE,interval '1 day') d(day)
        LEFT JOIN (
          SELECT completed_at::date AS day,COUNT(*) AS completed
          FROM app.migration_archive_record
          WHERE status='completed' AND completed_at>=CURRENT_DATE-6
          GROUP BY completed_at::date
        ) c ON c.day=d.day::date ORDER BY d.day
        """)
    List<Map<String,Object>> completedBookTrend();

    String HISTORY_FILTER = " WHERE (#{status,jdbcType=VARCHAR} IS NULL OR status=#{status,jdbcType=VARCHAR}) "+
        "AND (#{code,jdbcType=VARCHAR} IS NULL OR app.numeric_code_key(sjh)=app.numeric_code_key(#{code,jdbcType=VARCHAR}) OR app.numeric_code_key(bah)=app.numeric_code_key(#{code,jdbcType=VARCHAR})) ";
    @Select("SELECT * FROM app.migration_archive_record"+HISTORY_FILTER+" ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}")
    List<MigrationArchiveRecord> listBooks(@Param("status") String status,@Param("code") String code,@Param("limit") int limit,@Param("offset") int offset);
    @Select("SELECT COUNT(*) FROM app.migration_archive_record"+HISTORY_FILTER)
    long countBooks(@Param("status") String status,@Param("code") String code);

    @Select("""
        SELECT COUNT(*) FILTER(WHERE status='completed') AS completed,
          COUNT(*) FILTER(WHERE status IN ('partial','failed')) AS incomplete,
          COUNT(*) FILTER(WHERE status='completed' AND completed_at>=CURRENT_DATE) AS today,
          COALESCE(SUM(processed_images),0) AS images,COALESCE(SUM(migrated_bytes),0) AS bytes
        FROM app.migration_archive_record
        """)
    Map<String,Object> bookSummary();
}
