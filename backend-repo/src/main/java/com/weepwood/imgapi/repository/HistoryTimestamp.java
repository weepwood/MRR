package com.weepwood.imgapi.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** PostgreSQL 时间精度为微秒。写入向下截断，防止桶末采样因驱动四舍五入进入下一桶。 */
final class HistoryTimestamp {
    private HistoryTimestamp() { }

    static OffsetDateTime floor(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
    }

    // 闭区间的起点向上取整，排除比起点早不足一微秒的已存记录。
    static OffsetDateTime ceiling(Instant value) {
        return floor(value.plusNanos(999));
    }
}
