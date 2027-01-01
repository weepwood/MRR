package com.weepwood.imgapi.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Repository
public class SystemAvailabilityRepository {

    private static final RowMapper<Period> PERIOD_ROW_MAPPER = SystemAvailabilityRepository::mapPeriod;

    private final JdbcTemplate jdbcTemplate;

    public SystemAvailabilityRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Period> findOpenPeriod() {
        return jdbcTemplate.query("""
                SELECT id, status, started_at, ended_at, last_heartbeat_at, reason
                FROM app.system_availability_period
                WHERE ended_at IS NULL
                ORDER BY started_at DESC
                LIMIT 1 FOR UPDATE NOWAIT
                """, PERIOD_ROW_MAPPER).stream().findFirst();
    }

    public List<Period> findOverlapping(Instant rangeStart, Instant rangeEnd) {
        return jdbcTemplate.query("""
                SELECT id, status, started_at, ended_at, last_heartbeat_at, reason
                FROM app.system_availability_period
                WHERE started_at < ?
                  AND COALESCE(ended_at, CURRENT_TIMESTAMP) > ?
                ORDER BY started_at ASC
                """, PERIOD_ROW_MAPPER, toDatabaseTime(rangeEnd), toDatabaseTime(rangeStart));
    }

    public void insertOpen(String status, Instant startedAt, Instant heartbeatAt, String reason) {
        int inserted = jdbcTemplate.update("""
                INSERT INTO app.system_availability_period
                    (status, started_at, ended_at, last_heartbeat_at, reason)
                VALUES (?, ?, NULL, ?, ?)
                """, status, toDatabaseTime(startedAt), toDatabaseTime(heartbeatAt), reason);
        requireOnePeriod(inserted);
    }

    public void close(long id, Instant endedAt) {
        var end = toDatabaseTime(endedAt);
        int closed = jdbcTemplate.update("""
                UPDATE app.system_availability_period
                SET ended_at = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND ended_at IS NULL AND last_heartbeat_at <= ?
                """, end, id, end);
        requireOnePeriod(closed);
    }

    public void updateHeartbeat(long id, Instant heartbeatAt, String reason) {
        var observed = toDatabaseTime(heartbeatAt);
        int updated = jdbcTemplate.update("""
                UPDATE app.system_availability_period
                SET last_heartbeat_at = ?, reason = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND ended_at IS NULL AND last_heartbeat_at <= ?
                """, observed, reason, id, observed);
        requireOnePeriod(updated);
    }

    private static void requireOnePeriod(int updated) {
        if (updated != 1) throw new IllegalStateException("可用性区间写入未确认");
    }

    /** One bounded batch of expired closed monitoring periods; never deletes an open period. */
    public int deleteEndedBefore(Instant cutoff) {
        return jdbcTemplate.update("""
                DELETE FROM app.system_availability_period
                WHERE id IN (
                    SELECT id FROM app.system_availability_period
                    WHERE ended_at IS NOT NULL AND ended_at < ?
                    ORDER BY started_at ASC, id ASC
                    LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                AND ended_at IS NOT NULL AND ended_at < ?
                """, statement -> {
            statement.setQueryTimeout(5);
            statement.setObject(1, toDatabaseTime(cutoff));
            statement.setObject(2, toDatabaseTime(cutoff));
        });
    }

    private static Period mapPeriod(ResultSet resultSet, int rowNumber) throws SQLException {
        return new Period(
                resultSet.getLong("id"),
                resultSet.getString("status"),
                toInstant(resultSet.getObject("started_at", OffsetDateTime.class)),
                toNullableInstant(resultSet.getObject("ended_at", OffsetDateTime.class)),
                toInstant(resultSet.getObject("last_heartbeat_at", OffsetDateTime.class)),
                resultSet.getString("reason")
        );
    }

    private static OffsetDateTime toDatabaseTime(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    private static Instant toInstant(OffsetDateTime value) {
        return value.toInstant();
    }

    private static Instant toNullableInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    public record Period(
            long id,
            String status,
            Instant startedAt,
            Instant endedAt,
            Instant lastHeartbeatAt,
            String reason
    ) {
    }
}
