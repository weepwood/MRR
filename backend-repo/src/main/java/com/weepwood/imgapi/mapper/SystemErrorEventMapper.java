package com.weepwood.imgapi.mapper;

import com.weepwood.imgapi.dto.resp.SystemErrorOverviewDTO;
import com.weepwood.imgapi.entity.SystemErrorEvent;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface SystemErrorEventMapper {

    @Insert("""
            WITH receipt AS (
                INSERT INTO app.runtime_error_projection_receipt(event_id)
                VALUES (CAST(#{projectionEventId} AS UUID))
                ON CONFLICT DO NOTHING RETURNING event_id
            )
            INSERT INTO system_error_event (
                error_id, error_ids, fingerprint, level, module, logger_name, exception_type,
                message_summary, stack_trace, request_id, thread_name,
                first_seen_at, last_seen_at, occurrence_count, status, recent_seen_at
            ) SELECT
                #{errorId}, ARRAY[#{errorId}]::VARCHAR(32)[], #{fingerprint}, #{level}, #{module}, #{loggerName}, #{exceptionType},
                #{messageSummary}, #{stackTrace}, #{requestId}, #{threadName},
                #{firstSeenAt}, #{lastSeenAt}, 1, 'OPEN', ARRAY[#{lastSeenAt}]::TIMESTAMP WITHOUT TIME ZONE[]
            FROM receipt WHERE TRUE
            ON CONFLICT (fingerprint) DO UPDATE SET
                -- 迟到的历史投递只按发生时间进入最近 50 次。旧组的时间数组可能只回填了最后一次，
                -- 从尾部配对，保留没有时间的旧编号但不虚构发生次数。同一时刻以后到的投递优先。
                (error_ids, recent_seen_at) = (
                    SELECT array_agg(alias_id ORDER BY seen_at NULLS FIRST, distance DESC)
                               FILTER (WHERE alias_id IS NOT NULL),
                           array_agg(seen_at ORDER BY seen_at) FILTER (WHERE seen_at IS NOT NULL)
                    FROM (
                        SELECT EXCLUDED.error_id AS alias_id, EXCLUDED.last_seen_at AS seen_at, 0 AS distance
                        UNION ALL
                        SELECT system_error_event.error_ids[cardinality(system_error_event.error_ids) + 1 - n],
                               system_error_event.recent_seen_at[cardinality(system_error_event.recent_seen_at) + 1 - n],
                               n
                        FROM generate_series(1, LEAST(50, GREATEST(cardinality(system_error_event.error_ids),
                                                           cardinality(system_error_event.recent_seen_at)))) AS history(n)
                        ORDER BY seen_at DESC NULLS LAST, distance
                        LIMIT 50
                    ) AS recent
                ),
                level = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.level ELSE system_error_event.level END,
                module = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.module ELSE system_error_event.module END,
                logger_name = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.logger_name ELSE system_error_event.logger_name END,
                exception_type = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.exception_type ELSE system_error_event.exception_type END,
                message_summary = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.message_summary ELSE system_error_event.message_summary END,
                stack_trace = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.stack_trace ELSE system_error_event.stack_trace END,
                request_id = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.request_id ELSE system_error_event.request_id END,
                thread_name = CASE WHEN EXCLUDED.last_seen_at >= system_error_event.last_seen_at THEN EXCLUDED.thread_name ELSE system_error_event.thread_name END,
                first_seen_at = LEAST(system_error_event.first_seen_at, EXCLUDED.first_seen_at),
                last_seen_at = GREATEST(system_error_event.last_seen_at, EXCLUDED.last_seen_at),
                occurrence_count = system_error_event.occurrence_count + 1,
                status = CASE
                    WHEN system_error_event.status = 'RESOLVED' AND EXCLUDED.last_seen_at > COALESCE(system_error_event.resolved_at,system_error_event.last_seen_at) THEN 'OPEN'
                    ELSE system_error_event.status
                END,
                acknowledged_by = CASE
                    WHEN system_error_event.status = 'RESOLVED' AND EXCLUDED.last_seen_at > COALESCE(system_error_event.resolved_at,system_error_event.last_seen_at) THEN NULL
                    ELSE system_error_event.acknowledged_by
                END,
                resolved_at = CASE
                    WHEN system_error_event.status = 'RESOLVED' AND EXCLUDED.last_seen_at > COALESCE(system_error_event.resolved_at,system_error_event.last_seen_at) THEN NULL
                    ELSE system_error_event.resolved_at
                END
            """)
    int upsert(SystemErrorEvent event);

    @Select("""
            <script>
            SELECT id,
                   error_id AS errorId,
                   fingerprint,
                   level,
                   module,
                   logger_name AS loggerName,
                   exception_type AS exceptionType,
                   message_summary AS messageSummary,
                   request_id AS requestId,
                   thread_name AS threadName,
                   first_seen_at AS firstSeenAt,
                   last_seen_at AS lastSeenAt,
                   occurrence_count AS occurrenceCount,
                   status,
                   acknowledged_by AS acknowledgedBy,
                   resolved_at AS resolvedAt,
                   (SELECT COUNT(*) FROM UNNEST(recent_seen_at) AS recent_seen
                    WHERE recent_seen >= NOW() - INTERVAL '24 hours') AS recent24hCount
            FROM system_error_event
            <where>
                <if test="level != null">AND level = #{level}</if>
                <if test="status != null">AND status = #{status}</if>
                <if test="module != null">AND module ILIKE '%' || #{module} || '%'</if>
                <if test="since != null">AND last_seen_at &gt;= #{since}</if>
                <if test="keyword != null">
                    AND (
                        error_id ILIKE '%' || #{keyword} || '%'
                        OR EXISTS (
                            SELECT 1
                            FROM UNNEST(error_ids) AS error_alias
                            WHERE error_alias ILIKE '%' || #{keyword} || '%'
                        )
                        OR logger_name ILIKE '%' || #{keyword} || '%'
                        OR COALESCE(exception_type, '') ILIKE '%' || #{keyword} || '%'
                        OR message_summary ILIKE '%' || #{keyword} || '%'
                        OR COALESCE(request_id, '') ILIKE '%' || #{keyword} || '%'
                    )
                </if>
            </where>
            ORDER BY last_seen_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<SystemErrorEvent> search(
            @Param("keyword") String keyword,
            @Param("level") String level,
            @Param("status") String status,
            @Param("module") String module,
            @Param("since") java.time.LocalDateTime since,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM system_error_event
            <where>
                <if test="level != null">AND level = #{level}</if>
                <if test="status != null">AND status = #{status}</if>
                <if test="module != null">AND module ILIKE '%' || #{module} || '%'</if>
                <if test="since != null">AND last_seen_at &gt;= #{since}</if>
                <if test="keyword != null">
                    AND (
                        error_id ILIKE '%' || #{keyword} || '%'
                        OR EXISTS (
                            SELECT 1
                            FROM UNNEST(error_ids) AS error_alias
                            WHERE error_alias ILIKE '%' || #{keyword} || '%'
                        )
                        OR logger_name ILIKE '%' || #{keyword} || '%'
                        OR COALESCE(exception_type, '') ILIKE '%' || #{keyword} || '%'
                        OR message_summary ILIKE '%' || #{keyword} || '%'
                        OR COALESCE(request_id, '') ILIKE '%' || #{keyword} || '%'
                    )
                </if>
            </where>
            </script>
            """)
    long count(
            @Param("keyword") String keyword,
            @Param("level") String level,
            @Param("status") String status,
            @Param("module") String module,
            @Param("since") java.time.LocalDateTime since
    );

    @Select("""
            SELECT id,
                   error_id AS errorId,
                   fingerprint,
                   level,
                   module,
                   logger_name AS loggerName,
                   exception_type AS exceptionType,
                   message_summary AS messageSummary,
                   stack_trace AS stackTrace,
                   request_id AS requestId,
                   thread_name AS threadName,
                   first_seen_at AS firstSeenAt,
                   last_seen_at AS lastSeenAt,
                   occurrence_count AS occurrenceCount,
                   status,
                   acknowledged_by AS acknowledgedBy,
                   resolved_at AS resolvedAt
            FROM system_error_event
            WHERE id = #{id}
            """)
    SystemErrorEvent findById(@Param("id") long id);

    @Select("""
            SELECT DISTINCT module
            FROM system_error_event
            WHERE module IS NOT NULL AND module <> ''
            ORDER BY module
            LIMIT 500
            """)
    List<String> listModules();

    @Select("""
            SELECT COUNT(*) AS "totalGroups",
                   COALESCE(SUM(occurrence_count), 0) AS "totalOccurrences",
                   COUNT(*) FILTER (WHERE status = 'OPEN') AS "openGroups",
                   COUNT(*) FILTER (WHERE status = 'ACKNOWLEDGED') AS "acknowledgedGroups",
                   COUNT(*) FILTER (WHERE status = 'RESOLVED') AS "resolvedGroups",
                   COUNT(*) FILTER (WHERE level = 'ERROR') AS "errorGroups",
                   COUNT(*) FILTER (WHERE level = 'WARN') AS "warnGroups",
                   COUNT(*) FILTER (WHERE last_seen_at >= NOW() - INTERVAL '24 hours')
                       AS "recentOccurrences",
                   COUNT(*) FILTER (WHERE level = 'ERROR'
                       AND last_seen_at >= NOW() - INTERVAL '24 hours') AS "recentErrorGroups"
            FROM system_error_event
            """)
    SystemErrorOverviewDTO overview();

    @Update("""
            UPDATE system_error_event
            SET status = #{status},
                acknowledged_by = CASE WHEN #{status} = 'OPEN' THEN NULL ELSE #{username} END,
                resolved_at = CASE WHEN #{status} = 'RESOLVED' THEN NOW() ELSE NULL END
            WHERE id = #{id}
            """)
    int updateStatus(
            @Param("id") long id,
            @Param("status") String status,
            @Param("username") String username
    );
}
