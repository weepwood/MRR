package com.weepwood.imgapi.repository;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Bounded statistics, box and patient observation. Scan/HIS are not covered. */
public final class ArchiveIdentityPeerObservation {
    private ArchiveIdentityPeerObservation() {}

    public enum State { NOT_CHECKED, LIMIT_REACHED, CONFLICT, INCOMPLETE_CLAIMS, PARTIAL_NO_CONFLICT }

    public record Summary(State state, Integer statisticsCountLowerBound, Integer boxCountLowerBound,
                          Integer patientCountLowerBound, @JsonIgnore String fingerprint) {
        @Override public String toString() { return "ArchivePeerObservation[state=" + state + "]"; }
    }

    static Summary classify(String state, Integer statistics, Integer boxes, Integer patients, String fingerprint) {
        State parsed;
        try { parsed = State.valueOf(state); }
        catch (IllegalArgumentException | NullPointerException invalid) { throw invalid(); }
        if (parsed == State.NOT_CHECKED) {
            if (statistics != null || boxes != null || patients != null || fingerprint != null) throw invalid();
        } else {
            if (!validCount(statistics) || !validCount(boxes) || !validCount(patients)) throw invalid();
            boolean limited = statistics == 51 || boxes == 51 || patients == 51;
            if ((parsed == State.LIMIT_REACHED) != limited) throw invalid();
            if (parsed == State.PARTIAL_NO_CONFLICT
                    ? fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")
                    : fingerprint != null) throw invalid();
        }
        return new Summary(parsed,statistics,boxes,patients,fingerprint);
    }

    private static boolean validCount(Integer n) { return n != null && n >= 0 && n <= 51; }
    private static IllegalStateException invalid() { return new IllegalStateException("Invalid bounded peer observation"); }

    // Fixed table names only; each candidate branch uses an existing key/index.
    // A branch hitting 51 implies the deduplicated union contains at least 51 IDs.
    private static String claims(String table, String kind) {
        return """
                SELECT '%s' AS kind,s.id::bigint AS id,s.bah::text AS bah,s.sjh::text AS sjh,
                       s.archive_id,jsonb_build_array(to_jsonb(s),s.xmin::text) AS version
                FROM (
                    (SELECT x.id FROM %s x WHERE o.identity_state='COMPLETE'
                       AND o.resolution_state IN ('UNIQUE_MATCH','NO_MATCH')
                       AND app.numeric_code_key(x.bah)=o.bah_key LIMIT 51)
                    UNION
                    (SELECT x.id FROM %s x WHERE o.identity_state='COMPLETE'
                       AND o.resolution_state IN ('UNIQUE_MATCH','NO_MATCH')
                       AND length(o.shelf_key)<8 AND app.numeric_code_key(x.bah)=o.shelf_key LIMIT 51)
                    UNION
                    (SELECT x.id FROM %s x WHERE o.identity_state='COMPLETE'
                       AND o.resolution_state IN ('UNIQUE_MATCH','NO_MATCH')
                       AND app.numeric_code_key(x.sjh)=o.shelf_key LIMIT 51)
                    UNION
                    (SELECT x.id FROM %s x WHERE o.identity_state='COMPLETE'
                       AND o.resolution_state IN ('UNIQUE_MATCH','NO_MATCH')
                       AND x.archive_id=o.archive_id LIMIT 51)
                    LIMIT 51
                ) ids JOIN %s s ON s.id=ids.id
                """.formatted(kind,table,table,table,table,table);
    }

    // Outer observation supplies exact source-derived identity (alias o).
    static final String JOIN = """
            CROSS JOIN LATERAL (
                WITH claims AS MATERIALIZED (
                    %s UNION ALL %s UNION ALL %s
                ), assessed AS MATERIALIZED (
                    SELECT c.*,CASE
                        WHEN k.identity_state='COMPLETE' AND k.bah_key=o.bah_key AND k.shelf_key=o.shelf_key
                             AND (c.archive_id IS NULL OR c.archive_id=o.archive_id) THEN 'CONSISTENT'
                        WHEN k.identity_state='SHELF_ONLY' AND k.shelf_key=o.shelf_key
                             AND (c.archive_id IS NULL OR c.archive_id=o.archive_id) THEN 'SHELF_ONLY'
                        WHEN length(o.bah_key)>=8 AND k.identity_state='COMPLETE'
                             AND k.bah_key=o.bah_key AND k.shelf_key<>o.shelf_key
                             AND (o.archive_id IS NULL OR c.archive_id IS DISTINCT FROM o.archive_id)
                             THEN 'OTHER_ENCOUNTER'
                        ELSE 'CONFLICT' END AS claim_state
                    FROM claims c CROSS JOIN LATERAL app.archive_identity_key_v1(c.bah,c.sjh) k
                ), totals AS (
                    SELECT count(*) FILTER(WHERE kind='STATISTICS')::integer AS ns,
                           count(*) FILTER(WHERE kind='BOX')::integer AS nb,
                           count(*) FILTER(WHERE kind='PATIENT')::integer AS np,
                           count(*) FILTER(WHERE kind='PATIENT' AND claim_state IN ('CONSISTENT','SHELF_ONLY')) AS patient_peers,
                           coalesce(bool_or(claim_state='CONFLICT'),false) AS conflicting,
                           coalesce(bool_or(claim_state='SHELF_ONLY'),false) AS incomplete,
                           coalesce(jsonb_agg(jsonb_build_array(kind,id,version) ORDER BY kind,id),'[]'::jsonb) AS versions
                    FROM assessed
                ), decision AS (
                    SELECT *, CASE WHEN o.identity_state<>'COMPLETE'
                                      OR o.resolution_state NOT IN ('UNIQUE_MATCH','NO_MATCH') THEN 'NOT_CHECKED'
                         WHEN ns>=51 OR nb>=51 OR np>=51 THEN 'LIMIT_REACHED'
                         WHEN conflicting OR patient_peers>1 THEN 'CONFLICT'
                         WHEN incomplete THEN 'INCOMPLETE_CLAIMS'
                         ELSE 'PARTIAL_NO_CONFLICT' END AS peer_state
                    FROM totals
                )
                SELECT peer_state,
                       CASE WHEN peer_state<>'NOT_CHECKED' THEN ns END AS peer_statistics,
                       CASE WHEN peer_state<>'NOT_CHECKED' THEN nb END AS peer_boxes,
                       CASE WHEN peer_state<>'NOT_CHECKED' THEN np END AS peer_patients,
                       CASE WHEN peer_state='PARTIAL_NO_CONFLICT'
                         THEN encode(sha256(convert_to(jsonb_build_array(
                            'archive-peer-observation-v1',o.bah_key,o.shelf_key,o.archive_id,versions
                         )::text,'UTF8')),'hex') END AS peer_fingerprint
                FROM decision
            ) peers
            """.formatted(claims("app.mr_statistics","STATISTICS"),
                          claims("app.mr_archive_box_record","BOX"),
                          claims("app.mr_patient","PATIENT"));
}
