package com.zjcxph.imgapi.repository;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.stereotype.Repository;

import java.util.Set;

/**
 * Internal read-only observation for future identity transactions.
 * No outcome grants authority to create, link, disclose or modify a medical record.
 * Callers must enforce their own access, evidence and transaction revalidation.
 */
@Repository
public class ArchiveIdentityObservationRepository {
    private static final int REGISTRATION_LIMIT = 51;
    private static final int QUERY_TIMEOUT_SECONDS = 4;
    private static final String SQL = """
            WITH input AS MATERIALIZED (
                SELECT CAST(? AS text) AS bah, CAST(? AS text) AS sjh
            ), observation AS MATERIALIZED (
                SELECT i.*, k.bah_key, k.shelf_key,
                       k.identity_state, r.resolution_state, r.archive_id,
                       r.candidate_count_lower_bound, r.rule_version,
                       CASE WHEN k.identity_state IN ('COMPLETE','SHELF_ONLY')
                            THEN k.shelf_key::bigint END AS shelf_number
                FROM input i
                CROSS JOIN LATERAL app.archive_identity_key_v1(i.bah,i.sjh) k
                CROSS JOIN LATERAL app.resolve_archive_identity_v1(i.bah,i.sjh) r
            )
            SELECT o.identity_state,o.resolution_state,o.archive_id,
                   o.candidate_count_lower_bound,o.rule_version,
                   registration.n,registration.allocated,registration.vacant,registration.latest_count,
                   CASE WHEN o.identity_state='COMPLETE'
                        AND ((o.resolution_state='UNIQUE_MATCH' AND a.id=o.archive_id)
                             OR (o.resolution_state='NO_MATCH' AND o.archive_id IS NULL))
                        AND registration.latest_count<51 AND registration.allocated>0 AND registration.vacant=0
                   THEN encode(sha256(convert_to(jsonb_build_array(
                        'archive-identity-observation-v1',o.rule_version,o.bah,o.sjh,o.bah_key,o.shelf_key,
                        o.archive_id,a.bah,a.sjh,a.xmin::text,registration.versions
                        )::text,'UTF8')),'hex') END AS revision_fingerprint
            FROM observation o
            LEFT JOIN app.mr_archive a ON a.id=o.archive_id
            CROSS JOIN LATERAL (
                SELECT count(*) FILTER (WHERE e.state<>'REVOKED')::integer AS n,
                       count(*) FILTER (WHERE e.state='ALLOCATED')::integer AS allocated,
                       count(*) FILTER (WHERE e.state='VACANT')::integer AS vacant,
                       count(*)::integer AS latest_count,
                       coalesce(jsonb_agg(jsonb_build_array(e.source_key,e.revision,e.state,e.evidence_ref)
                           ORDER BY e.source_key),'[]'::jsonb) AS versions
                FROM (
                    SELECT DISTINCT ON (s.source_key) s.source_key,s.revision,s.state,s.evidence_ref
                    FROM app.mrr_shelf_registration_event s
                    WHERE s.shelf_number=o.shelf_number
                    ORDER BY s.source_key,s.revision DESC LIMIT 51
                ) e
            ) registration
            """;

    public enum RegistrationState { NOT_CHECKED, UNKNOWN, ALLOCATED, VACANT, CONFLICT, LIMIT_REACHED }
    public enum ReviewState {
        IDENTITY_REVIEW_REQUIRED, LIMIT_REACHED, REGISTRATION_CONFLICT,
        REGISTRATION_REQUIRED, EXISTING_MASTER_REVIEW, CREATE_EVIDENCE_REQUIRED
    }

    public record Observation(String identityState, String resolutionState, String observedArchiveId,
                              int candidateCountLowerBound, RegistrationState registrationState,
                              Integer registrationCountLowerBound, Integer latestRegistrationCountLowerBound,
                              int resolverRuleVersion, ReviewState reviewState,
                              @com.fasterxml.jackson.annotation.JsonIgnore String revisionFingerprint) {
        @Override public String toString() {
            return "ArchiveIdentityObservation[identityState=" + identityState
                    + ",resolutionState=" + resolutionState + ",reviewState=" + reviewState + "]";
        }
    }

    private final JdbcTemplate jdbc;

    public ArchiveIdentityObservationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Observation observe(String bah, String sjh) {
        if ((bah != null && bah.length() > 2000) || (sjh != null && sjh.length() > 2000)) {
            throw new IllegalArgumentException("Identity observation input exceeds source limit");
        }
        var rows = jdbc.query(SQL, statement -> {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.setString(1, bah);
            statement.setString(2, sjh);
        }, (rs, row) -> mapObservation(rs));
        if (rows.size() != 1) throw invalidObservation();
        return rows.getFirst();
    }

    private static Observation mapObservation(ResultSet rs) throws SQLException {
        return classify(
                rs.getString("identity_state"), rs.getString("resolution_state"),
                rs.getObject("archive_id", Long.class),
                rs.getObject("candidate_count_lower_bound", Integer.class),
                rs.getObject("rule_version", Integer.class),
                rs.getObject("n", Integer.class), rs.getObject("allocated", Integer.class),
                rs.getObject("vacant", Integer.class),
                rs.getObject("latest_count", Integer.class), rs.getString("revision_fingerprint"));
    }

    private static IllegalStateException invalidObservation() {
        // Never put source codes or database payloads into the exception.
        return new IllegalStateException("Invalid archive identity observation contract");
    }

    static Observation classify(String identity, String resolution, Long archiveId, Integer candidates,
                                Integer ruleVersion, Integer count, Integer allocated, Integer vacant,
                                Integer latestCount, String revisionFingerprint) {
        if (identity == null || resolution == null || candidates == null || ruleVersion == null
                || ruleVersion != 1 || candidates < 0 || candidates > 4
                || count == null || allocated == null || vacant == null || latestCount == null
                || count < 0 || latestCount < count || latestCount > REGISTRATION_LIMIT
                || allocated < 0 || vacant < 0
                || allocated > count || vacant > count || allocated + vacant != count) throw invalidObservation();

        boolean complete = "COMPLETE".equals(identity);
        boolean shelfOnly = "SHELF_ONLY".equals(identity);
        boolean checked = complete || shelfOnly;
        boolean unique = "UNIQUE_MATCH".equals(resolution);
        boolean validResolution = checked ? switch (resolution) {
            case "NO_MATCH" -> candidates == 0;
            case "AMBIGUOUS" -> candidates >= 2;
            case "CODE_CONFLICT" -> candidates == 1;
            case "UNIQUE_MATCH" -> complete && candidates == 1;
            case "SHELF_ONLY_CANDIDATE" -> shelfOnly && candidates == 1;
            default -> false;
        } : Set.of("INVALID_CODE","CODE_CONFLICT","IDENTITY_INSUFFICIENT").contains(identity)
                && identity.equals(resolution) && candidates == 0 && latestCount == 0;
        if (!validResolution || (unique ? archiveId == null || archiveId <= 0 : archiveId != null))
            throw invalidObservation();

        RegistrationState registration = !checked ? RegistrationState.NOT_CHECKED
                : latestCount == REGISTRATION_LIMIT ? RegistrationState.LIMIT_REACHED
                : count == 0 ? RegistrationState.UNKNOWN
                : allocated > 0 && vacant > 0 ? RegistrationState.CONFLICT
                : vacant > 0 ? RegistrationState.VACANT : RegistrationState.ALLOCATED;
        ReviewState review;
        if (!complete || (!unique && !"NO_MATCH".equals(resolution))) {
            review = ReviewState.IDENTITY_REVIEW_REQUIRED;
        } else if (registration == RegistrationState.LIMIT_REACHED) {
            review = ReviewState.LIMIT_REACHED;
        } else if (registration == RegistrationState.VACANT || registration == RegistrationState.CONFLICT) {
            review = ReviewState.REGISTRATION_CONFLICT;
        } else if (registration == RegistrationState.UNKNOWN) {
            review = ReviewState.REGISTRATION_REQUIRED;
        } else {
            review = unique ? ReviewState.EXISTING_MASTER_REVIEW : ReviewState.CREATE_EVIDENCE_REQUIRED;
        }
        boolean reviewable = review == ReviewState.EXISTING_MASTER_REVIEW || review == ReviewState.CREATE_EVIDENCE_REQUIRED;
        if (reviewable ? revisionFingerprint == null || !revisionFingerprint.matches("[0-9a-f]{64}")
                : revisionFingerprint != null) throw invalidObservation();

        // Revision is an internal observation only, not proof of authority or a durable sequence.
        return new Observation(identity,resolution,unique ? archiveId.toString() : null,candidates,
                registration,checked ? count : null,checked ? latestCount : null,ruleVersion,review,revisionFingerprint);
    }
}
