package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.dto.resp.MigrationReadinessDTO;
import com.weepwood.imgapi.dto.resp.MigrationStatisticsDTO;
import com.weepwood.imgapi.dto.resp.OssUploadResult;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.ImageMigrationLog;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.Scan;

import java.util.List;
import java.util.Map;

public interface MigrationService {

    OssUploadResult uploadSingleScan(Integer scanId);

    OssUploadResult uploadLoadedScan(Scan scan);

    default List<OssUploadResult> uploadByBah(String bah) {
        return uploadByBah(bah, null);
    }

    List<OssUploadResult> uploadByBah(String bah, String sjh);

    MigrationStatisticsDTO getStatistics();

    MigrationReadinessDTO getReadiness(int sampleSize);

    List<Scan> getPendingMigrations(int limit);

    List<Scan> getPendingMigrations(int limit, String folder);

    List<Map<String, Object>> getPendingFolders();

    String getOssSignedUrl(Integer scanId);

    List<ImageMigrationLog> getMigrationLogs(String status, int page, int size);

    long countMigrationLogs(String status);

    void enrichWithPresignedUrl(ImageMigrationLog log);

    MigrationJob createMigrationJob(MigrationJobRequest request);

    MigrationJob getMigrationJob(Long id);

    PageResult<MigrationJob> listMigrationJobs(int page, int size);

    MigrationJob cancelMigrationJob(Long id);

    MigrationJob pauseMigrationJob(Long id);
    MigrationJob resumeMigrationJob(Long id);
    PageResult<com.weepwood.imgapi.entity.MigrationArchiveRecord> listArchiveHistory(String status,String code,int page,int size);
    Map<String,Object> archiveHistorySummary();
    List<Map<String,Object>> nextArchiveCandidates();
    Map<String,Object> archiveUnmigratedImages(long recordId,int afterId,int limit);

    int retryFailedScans(List<Integer> scanIds);

    boolean hasActiveMigrationJob();
}
