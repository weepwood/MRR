package com.weepwood.imgapi.repository;

import com.weepwood.imgapi.service.ArchiveReadModel;
import com.weepwood.imgapi.service.ArchiveReadModel.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.List;

/** Internal, bounded observations. Called only within the read assembler transaction. */
@Repository
public class ArchiveReadObservationRepository {
    private final JdbcTemplate jdbc;

    public ArchiveReadObservationRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public StatisticsObservation statistics(long id) {
        return single(jdbc.query("""
                SELECT master_id::text AS master_id, selection_state,
                       candidate_statistics_id::text AS candidate_statistics_id,
                       linked_count_lower_bound, rule_version
                FROM app.archive_statistics_candidate_v1(?)
                """, ps->ps.setLong(1,id), (rs,row)->new StatisticsObservation(
                rs.getString("master_id"),rs.getString("selection_state"),rs.getString("candidate_statistics_id"),
                rs.getObject("linked_count_lower_bound",Integer.class),rs.getInt("rule_version"))));
    }

    public ImageObservation images(long id) {
        return single(jdbc.query("""
                SELECT a.id::text AS master_id,
                    (SELECT CASE WHEN count(*) >= 1001 THEN count(*)
                                 WHEN bool_or(NOT consistent) THEN NULL ELSE count(*) END FROM (
                        SELECT COALESCE(k.identity_state='COMPLETE' AND k.bah_key=m.bah_key
                            AND k.shelf_key=m.shelf_key AND length(k.bah_key)<=8
                            AND length(k.shelf_key)<=8,false) AS consistent
                        FROM app.mr_scan s
                        CROSS JOIN LATERAL app.archive_identity_key_v1(s.bah,s.sjh) k
                        CROSS JOIN LATERAL app.archive_identity_key_v1(a.bah,a.sjh) m
                        WHERE s.archive_id=a.id AND s.uploadflag<>0
                        LIMIT ?
                    ) bounded) AS linked_count
                FROM app.mr_archive a WHERE a.id=?
                """,ps->{ps.setLong(1,ArchiveReadModel.IMAGE_OBSERVATION_LIMIT);ps.setLong(2,id);},
                (rs,row)->new ImageObservation(rs.getString("master_id"),rs.getObject("linked_count",Long.class))));
    }

    public BoxObservation boxes(long id) {
        return single(jdbc.query("""
                SELECT a.id::text AS master_id,
                    (SELECT CASE WHEN count(*) >= 51 THEN count(*)::integer
                                 WHEN bool_or(NOT consistent) THEN NULL ELSE count(*)::integer END FROM (
                        SELECT COALESCE(k.identity_state='COMPLETE' AND k.bah_key=m.bah_key
                            AND k.shelf_key=m.shelf_key AND length(k.bah_key)<=8
                            AND length(k.shelf_key)<=8,false) AS consistent
                        FROM app.mr_archive_box_record b
                        CROSS JOIN LATERAL app.archive_identity_key_v1(b.bah,b.sjh) k
                        CROSS JOIN LATERAL app.archive_identity_key_v1(a.bah,a.sjh) m
                        WHERE b.archive_id=a.id LIMIT 51
                    ) bounded) AS linked_count
                FROM app.mr_archive a WHERE a.id=?
                """,ps->ps.setLong(1,id),(rs,row)->new BoxObservation(
                rs.getString("master_id"),rs.getObject("linked_count",Integer.class))));
    }

    private static <T> T single(List<T> rows) {
        if (rows==null || rows.size()!=1 || rows.getFirst()==null)
            throw new IllegalStateException("Invalid archive read observation result");
        return rows.getFirst();
    }
}
