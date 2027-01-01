package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.MigrationArchiveRecord;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.utils.PaginationUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Read side of archive migration attempts. Job execution retains ownership of invalidation. */
final class MigrationArchiveHistoryQuery {
    private static final Set<String> STATES = Set.of(
            "running", "paused", "completed", "partial", "failed", "cancelled", "interrupted");
    private final MigrationJobMapper mapper;
    private final AtomicLong generation = new AtomicLong();
    private final MigrationSummaryCache<Map<String, Object>> summary =
            new MigrationSummaryCache<>(15_000L, generation);

    MigrationArchiveHistoryQuery(MigrationJobMapper mapper) {
        this.mapper = mapper;
    }

    PageResult<MigrationArchiveRecord> list(String status, String code, int page, int size) {
        if (status != null && !STATES.contains(status)) {
            throw new IllegalArgumentException("无效的病案迁移状态");
        }
        if (code != null && code.length() > 64) {
            throw new IllegalArgumentException("编号过长");
        }
        int offset = PaginationUtils.calculateOffset(page, size);
        var records = mapper.listBooks(status, code, size, offset);
        return PageResult.of(records, mapper.countBooks(status, code), page, size);
    }

    Map<String, Object> summary() {
        return summary.get(() -> {
            var result = new HashMap<>(mapper.bookSummary());
            result.put("daily", mapper.completedBookTrend().stream().map(Map::copyOf).toList());
            return Map.copyOf(result);
        });
    }

    void invalidate() {
        generation.incrementAndGet();
    }
}
