package com.zjcxph.imgapi.service;

import com.zjcxph.imgapi.dto.req.ArchiveBoxLookupRequest;
import com.zjcxph.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.zjcxph.imgapi.dto.resp.ArchiveBoxGroupDTO;
import com.zjcxph.imgapi.dto.resp.ArchiveBoxLookupRow;
import com.zjcxph.imgapi.dto.resp.ArchiveBoxSummaryDTO;
import com.zjcxph.imgapi.dto.resp.PageResult;
import com.zjcxph.imgapi.entity.ArchiveBoxRecord;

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
