package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Manual evidence attestation only. No automatic registration or medical-record writes. */
@Service
public class ShelfRegistrationService {
    private final JdbcTemplate jdbc;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final MedicalAccess access;
    private final boolean enabled;
    private final Set<String> sources;

    public ShelfRegistrationService(JdbcTemplate jdbc, DeploymentReadinessService readiness,
            MaintenanceModeService maintenance, MedicalAccess access,
            @Value("${app.data-quality.shelf-registration-enabled:false}") boolean enabled,
            @Value("${app.data-quality.shelf-registration-sources:}") String sources) {
        this.jdbc = jdbc;
        this.readiness = readiness;
        this.maintenance = maintenance;
        this.access = access;
        this.enabled = enabled;
        this.sources = Arrays.stream(sources.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).peek(s -> {
                    if (!s.matches("[a-z0-9][a-z0-9_-]{0,63}"))
                        throw new IllegalArgumentException("Invalid shelf registration source configuration");
                }).collect(Collectors.toUnmodifiableSet());
    }

    public record Event(String shelfNumber, String sourceKey, int revision, String state,
                        String evidenceRef, String actorId, String recordedAt) {}
    public record History(boolean writable, List<Event> events, Integer nextBefore) {}
    public record Evidence(String evidenceRef,String shelfNumber,String sourceKey,int revision,String state,
                           String attestedBy) {}

    private static final String FIELDS =
            "shelf_number,source_key,revision,state,evidence_ref,actor_id,recorded_at";
    private static Event map(ResultSet rs, int row) throws SQLException {
        return new Event(rs.getString("shelf_number"),rs.getString("source_key"),rs.getInt("revision"),
                rs.getString("state"),rs.getString("evidence_ref"),rs.getString("actor_id"),
                rs.getString("recorded_at"));
    }
    private boolean writable() { return enabled && !sources.isEmpty() && !readiness.isReadOnly() && !maintenance.isEnabled(); }
    private void requireWritable() {
        if (!enabled || readiness.isReadOnly() || maintenance.isEnabled())
            throw new BusinessException(503,"上架号登记写入已关闭或系统只读");
    }
    private static long shelf(String value) {
        try {
            if (value == null || !value.matches("[0-9]{1,32}")) throw new NumberFormatException();
            long number = Long.parseLong(value);
            if (number <= 0) throw new NumberFormatException();
            return number;
        } catch (NumberFormatException invalid) {
            throw new BusinessException(400,"无效上架号");
        }
    }
    private static void sourceSyntax(String source) {
        if (source == null || !source.matches("[a-z0-9][a-z0-9_-]{0,63}"))
            throw new BusinessException(400,"无效登记来源");
    }

    /** Internal service; HTTP reads and their disclosure policy are wired separately. */
    @Transactional(readOnly=true,timeout=5)
    public History history(String shelfNumber,String source,int before) {
        long number = shelf(shelfNumber);
        sourceSyntax(source);
        if (before < 0) throw new BusinessException(400,"无效版本游标");
        var session = com.weepwood.imgapi.utils.AuthContext.getCurrentUser();
        if (session == null || session.getId() == null) throw new BusinessException(401,"请先登录");
        access.require(session.getId(),"system:manage","record:manage");
        List<Event> rows = jdbc.query("SELECT "+FIELDS+" FROM app.mrr_shelf_registration_event"
                +" WHERE shelf_number=? AND source_key=? AND (?=0 OR revision<?)"
                +" ORDER BY revision DESC LIMIT 51",ShelfRegistrationService::map,number,source,before,before);
        boolean more = rows.size() > 50;
        List<Event> page = List.copyOf(rows.subList(0,Math.min(rows.size(),50)));
        return new History(writable() && sources.contains(source),page,more?page.getLast().revision():null);
    }

    private static boolean uuidSyntax(String ref) {
        return ref != null && ref.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && !ref.equals("00000000-0000-0000-0000-000000000000");
    }
    private long validateTransition(String shelfNumber,String source,int expectedRevision,String state) {
        requireWritable();
        long number = shelf(shelfNumber);
        sourceSyntax(source);
        if (!sources.contains(source)) throw new BusinessException(400,"未配置可信登记来源");
        if (expectedRevision < 0 || expectedRevision == Integer.MAX_VALUE
                || state == null || !Set.of("ALLOCATED","VACANT","REVOKED").contains(state))
            throw new BusinessException(400,"无效登记参数");
        return number;
    }

    private Event requireTransition(long number,String source,int expectedRevision,String state) {
        var previous = jdbc.query("SELECT "+FIELDS+" FROM app.mrr_shelf_registration_event"
                +" WHERE shelf_number=? AND source_key=? ORDER BY revision DESC LIMIT 1",
                ShelfRegistrationService::map,number,source).stream().findFirst().orElse(null);
        if ((previous == null ? 0 : previous.revision()) != expectedRevision)
            throw new BusinessException(409,"登记版本已变化，请刷新");
        boolean active = previous != null && !"REVOKED".equals(previous.state());
        if (active != "REVOKED".equals(state))
            throw new BusinessException(409,"登记必须先撤销才能重新确认");
        return previous;
    }

    /** Internal-only manual attestation of a controlled artifact reference and digest.
     * The external artifact has not been read or authenticated by this service.
     */
    @Transactional(timeout=5)
    public Evidence recordEvidence(String shelfNumber,String source,int expectedRevision,String state,
                                   String artifactRef,String sha256) {
        long number = validateTransition(shelfNumber,source,expectedRevision,state);
        if (!uuidSyntax(artifactRef) || sha256 == null || !sha256.matches("[0-9a-f]{64}"))
            throw new BusinessException(400,"无效证据元数据");
        var actor = access.requireCurrentWrite("system:manage","record:manage");
        requireWritable();
        requireTransition(number,source,expectedRevision,state);
        String ref = UUID.randomUUID().toString();
        int revision = expectedRevision+1;
        jdbc.update("""
                INSERT INTO app.mrr_shelf_evidence
                    (evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                VALUES (?,?,?,?,?,?,?,?)
                """,ref,number,source,revision,state,UUID.fromString(artifactRef),sha256,actor.getId());
        return new Evidence(ref,Long.toString(number),source,revision,state,actor.getId().toString());
    }

    @Transactional(timeout=5)
    public Event append(String shelfNumber,String source,int expectedRevision,String state,String evidenceRef) {
        long number = validateTransition(shelfNumber,source,expectedRevision,state);
        if (!uuidSyntax(evidenceRef))
            throw new BusinessException(400,"无效证据引用");
        var actor = access.requireCurrentWrite("system:manage","record:manage");
        requireWritable();
        var previous = requireTransition(number,source,expectedRevision,state);
        boolean matches = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM app.mrr_shelf_evidence
                    WHERE evidence_ref=? AND shelf_number=? AND source_key=? AND revision=? AND state=?)
                """,Boolean.class,evidenceRef,number,source,expectedRevision+1,state));
        if (!matches) throw new BusinessException(409,"证据不存在或与本次登记不匹配");
        try {
            return jdbc.queryForObject("""
                    INSERT INTO app.mrr_shelf_registration_event
                        (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id)
                    VALUES (?,?,?,?,?,?,?) RETURNING
                        shelf_number,source_key,revision,state,evidence_ref,actor_id,recorded_at
                    """,ShelfRegistrationService::map,number,source,expectedRevision+1,state,
                    previous==null?null:previous.state(),evidenceRef,actor.getId());
        } catch (DuplicateKeyException collision) {
            throw new BusinessException(409,"登记版本已变化，请刷新");
        }
    }
}
