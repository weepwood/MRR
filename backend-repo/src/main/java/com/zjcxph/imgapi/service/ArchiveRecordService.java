package com.zjcxph.imgapi.service;

import com.zjcxph.imgapi.entity.ArchiveRecord;
import com.zjcxph.imgapi.entity.Scan;

import java.util.List;

public interface ArchiveRecordService {
    ArchiveRecord findById(Long id);

    ArchiveRecord findByCode(String bah, String sjh);

    /** Read-only compatibility lookup. A request to create from a supplied shelf is rejected. */
    Long resolveArchiveId(String bah, String sjh, boolean createWhenSjhPresent);

    /** Null means master not found; empty list means observed master has no active linked scans. */
    List<Scan> findScans(Long archiveId);
}
