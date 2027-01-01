package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.ArchiveBoxLookupRequest;
import com.weepwood.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.weepwood.imgapi.dto.resp.ArchiveBoxGroupDTO;
import com.weepwood.imgapi.dto.resp.ArchiveBoxLookupRow;
import com.weepwood.imgapi.dto.resp.ArchiveBoxSummaryDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;

import java.util.List;

public interface ArchiveBoxRecordService {

    ArchiveBoxRecord create(ArchiveBoxRecordRequest request);

    ArchiveBoxRecord update(Long id, ArchiveBoxRecordRequest request);

    boolean delete(Long id, String expectedVersion);

    ArchiveBoxRecord findById(Long id);

    PageResult<ArchiveBoxRecord> getRecordPage(
            int page, int size, String keyword, String bah, String sjh, String boxNo,
            String status, String sortBy, String sortOrder);

    List<ArchiveBoxRecord> findPage(
            int page,
            int size,
            String keyword,
            String bah,
            String sjh,
            String boxNo,
            String status,
            String sortBy,
            String sortOrder
    );

    long countPage(String keyword, String bah, String sjh, String boxNo, String status);

    List<ArchiveBoxLookupRow> lookupBatch(ArchiveBoxLookupRequest request);

    List<ArchiveBoxRecord> findByRecordCode(String code);

    List<ArchiveBoxRecord> findByBoxNo(String boxNo);

    ArchiveBoxSummaryDTO getSummary();

    PageResult<ArchiveBoxGroupDTO> getBoxGroupPage(int page, int size, String keyword);

    List<ArchiveBoxGroupDTO> findBoxGroups(int page, int size, String keyword);

    long countBoxGroups(String keyword);
}
