package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.cache.CacheManager;
import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Explicit, single-record repair; existing preview is not write authorization. */
@Service
public class DataQualityRepairOrderService {
    private final JdbcTemplate jdbc;
    private final DataQualityService quality;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final boolean enabled;
    private final MedicalAccess medicalAccess;
    private final CacheManager cacheManager;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.transaction.PlatformTransactionManager patientAuditManager;
    private static final org.slf4j.Logger patientAuditLog=org.slf4j.LoggerFactory.getLogger(DataQualityRepairOrderService.class);
    @Value("${app.data-quality.census-repair-enabled:false}")
    private boolean censusRepairEnabled;
    @Value("${app.data-quality.patient-review-enabled:false}")
    private boolean patientReviewEnabled;
    @Value("${app.data-quality.patient-link-execution-enabled:false}")
    private boolean patientLinkExecutionEnabled;

    public DataQualityRepairOrderService(JdbcTemplate jdbc, DataQualityService quality,
            DeploymentReadinessService readiness, MaintenanceModeService maintenance,
            @Value("${app.data-quality.repair-enabled:false}") boolean enabled, MedicalAccess medicalAccess, CacheManager cacheManager) {
        this.jdbc = jdbc;
        this.quality = quality;
        this.readiness = readiness;
        this.maintenance = maintenance;
        this.enabled = enabled;
        this.medicalAccess = medicalAccess;
        this.cacheManager = cacheManager;
    }

    public record Order(long id, Long issueId, Integer scanId, long targetArchiveId,
                        String status, long proposedBy, Long approvedBy, Long reopenedFrom, String entityType, String entityId, String censusJobId, String censusReviewEventId) {}
    // Fixed allowlist; table identifiers never originate from an HTTP parameter.
    private enum Scope {
        SCAN("mr_scan","SCAN_ARCHIVE_LINK_MISSING_ESTIMATED","app.mr_scan","uploadflag"),
        BOX("mr_archive_box_record","BOX_ARCHIVE_LINK_MISSING","app.mr_archive_box_record","CASE WHEN status='NORMAL' THEN 1 ELSE 0 END");
        final String type, check, table, active;
        Scope(String type,String check,String table,String active) {
            this.type=type;this.check=check;this.table=table;this.active=active;
        }
        static Scope from(Object type,Object check) {
            for(var scope:values()) if(scope.type.equals(type) && scope.check.equals(check)) return scope;
            throw conflict("仅支持成功检查中的扫描或正常装箱缺失关联");
        }
        static Scope of(Order order) {
            for(var scope:values()) if(scope.type.equals(order.entityType())) return scope;
            throw conflict("不支持的工单类型");
        }
        long parse(Object raw) {
            try {
                long id=Long.parseLong(String.valueOf(raw));
                if(id<=0 || (this==SCAN && id>Integer.MAX_VALUE)) throw new NumberFormatException();
                return id;
            } catch(NumberFormatException invalid) { throw conflict("无效关联记录"); }
        }
    }
    private record Source(Long archiveId, String fingerprint, String revision, String bah, String sjh, Integer active) {}
    private record Candidate(long archiveId, String fingerprint) {}
    private record State(Order order, String sourceFingerprint, String targetFingerprint, String appliedRevision, boolean fresh) {}
    public boolean enabled() { return enabled; }

    public record Workbench(boolean enabled, long actorId, List<Order> orders, Map<String,String> compensationHints,
                            Map<String,String> transitionBlocks) {}
    public record Event(long id,long orderId,long actorId,String action,Long beforeArchiveId,Long afterArchiveId,String createdAt) {}

    @Transactional(readOnly = true, timeout = 5)
    public Workbench list(Long archiveId, Long issueId, Long before, long actor) {
        if (actor<=0 || (archiveId!=null && archiveId<=0) || (issueId!=null && issueId<=0) || (before!=null && before<=0))
            throw new BusinessException(400,"无效查询参数");
        StringBuilder sql=new StringBuilder("SELECT id,issue_id,scan_id,target_archive_id,status,proposed_by,approved_by,reopened_from,entity_type,entity_id,census_job_id,census_review_event_id,"
                + " approved_at <= clock_timestamp()-interval '24 hours' AS expired FROM app.mrr_data_quality_repair_order WHERE true");
        java.util.ArrayList<Object> args=new java.util.ArrayList<>();
        if (archiveId!=null) { sql.append(" AND target_archive_id=?"); args.add(archiveId); }
        if (issueId!=null) {
            var rows=jdbc.queryForList("SELECT entity_type,check_code,entity_id FROM app.mrr_data_quality_issue WHERE id=?",issueId);
            Scope scope=null; long entity=0;
            if (!rows.isEmpty()) {
                var row=rows.getFirst();
                try { scope=Scope.from(row.get("entity_type"),row.get("check_code")); entity=scope.parse(row.get("entity_id")); }
                catch(BusinessException invalid) { scope=null; }
            }
            if(scope!=null) {
                sql.append(" AND (issue_id=? OR (entity_type=? AND entity_id=?))");
                args.add(issueId);args.add(scope.type);args.add(entity);
            } else { sql.append(" AND issue_id=?"); args.add(issueId); }
        }
        if (before!=null) { sql.append(" AND id<?"); args.add(before); }
        sql.append(" ORDER BY id DESC LIMIT 50");
        Map<String,String> blocks = new java.util.HashMap<>();
        List<Order> orders=jdbc.query(sql.toString(),(rs,n)-> {
            Order order = new Order(rs.getLong(1),rs.getObject(2,Long.class),rs.getObject(3,Integer.class),
                    rs.getLong(4),rs.getString(5),rs.getLong(6),rs.getObject(7,Long.class),rs.getObject(8,Long.class),
                    rs.getString(9),rs.getString(10),rs.getString(11),rs.getString(12));
            String key = Long.toString(order.id());
            if (order.censusJobId()!=null && !censusRepairEnabled && List.of("PROPOSED","APPROVED").contains(order.status())) {
                blocks.put(key,"CENSUS_DISABLED");
            } else if ("APPROVED".equals(order.status()) && !"mr_patient".equals(order.entityType()) && rs.getBoolean("expired")) {
                blocks.put(key,"APPROVAL_EXPIRED");
            }
            return order;
        },args.toArray());
        return new Workbench(enabled && !readiness.isReadOnly() && !maintenance.isEnabled(), actor, orders,
                RepairCompensationPreview.read(jdbc, orders), blocks);
    }

    @Transactional(readOnly = true, timeout = 5)
    public List<Event> events(long id, long after) {
        get(id);
        return readEvents(id, after, 100);
    }

    private List<Event> readEvents(long id, long after, int limit) {
        return jdbc.query("""
                SELECT id,actor_id,action,before_archive_id,after_archive_id,created_at::text,order_id
                FROM app.mrr_data_quality_repair_event WHERE order_id=? AND id>?
                ORDER BY id LIMIT ?
                """,(rs,n)->new Event(rs.getLong(1),rs.getLong(7),rs.getLong(2),rs.getString(3),
                rs.getObject(4,Long.class),rs.getObject(5,Long.class),rs.getString(6)),id,Math.max(0,after),limit);
    }

    @Transactional(readOnly = true, timeout = 5)
    public Order get(long id) { return state(id, false).order(); }

    @Transactional(timeout = 5)
    public Order propose(long issueId, long actor) {
        guard(actor);
        var issue = quality.getIssue(issueId);
        if (!"SUCCESS".equals(issue.get("runStatus"))) throw conflict("仅支持成功检查中的缺失关联");
        Scope scope=Scope.from(issue.get("entityType"),issue.get("checkCode"));
        long entity=scope.parse(issue.get("entityId"));
        lockArchive();
        var source=source(scope,entity);
        var preview = quality.previewRepair(issueId);
        if (!Boolean.TRUE.equals(preview.get("deterministic"))) throw conflict("不存在确定性修复候选");
        var candidate = uniqueCandidate(source);
        if (source.archiveId() != null) throw conflict("记录已有主档关联");
        Long prior = jdbc.query("""
                SELECT id FROM app.mrr_data_quality_repair_order
                WHERE entity_type=? AND entity_id=? AND status IN ('PROPOSED','APPROVED','APPLIED','VERIFIED')
                FOR UPDATE NOWAIT
                """,(rs,n)->rs.getLong(1),scope.type,entity).stream().findFirst().orElse(null);
        if (prior != null) {
            // A fresh successful run must have started after verification, not merely completed later.
            // Reopen only a real recurrence (the current source was locked and confirmed unlinked above).
            boolean recurrent = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM app.mrr_data_quality_repair_order o
                      JOIN app.mrr_data_quality_issue i ON i.id=?
                      JOIN app.mrr_data_quality_run r ON r.id=i.run_id
                      WHERE o.id=? AND o.status='VERIFIED' AND o.issue_id<>i.id
                        AND i.entity_type=o.entity_type AND i.entity_id=CAST(o.entity_id AS text)
                        AND i.check_code=?
                        AND r.status='SUCCESS' AND r.started_at>o.updated_at
                        AND r.completed_at IS NOT NULL AND i.detected_at>=r.started_at)
                    """,Boolean.class,issueId,prior,scope.check));
            if (!recurrent) throw conflict("该记录已有有效修复工单，需在复验后重新成功检查");
            Order previous = get(prior);
            change(prior,"SUPERSEDED");
            // This event records an order transition, not a modification of the medical link.
            audit(previous,actor,"SUPERSEDED",null,null);
        }
        Long id = jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_repair_order(issue_id,scan_id,target_archive_id,source_fingerprint,target_fingerprint,status,proposed_by,reopened_from,entity_type,entity_id)
                VALUES (?,?,?,?,?,'PROPOSED',?,?,?,?) RETURNING id
                """, Long.class, issueId, scope==Scope.SCAN ? (int)entity : null, candidate.archiveId(), source.fingerprint(), candidate.fingerprint(), actor,prior,scope.type,entity);
        return audit(new Order(id, issueId, scope == Scope.SCAN ? (int) entity : null, candidate.archiveId(),
                "PROPOSED", actor, null, prior, scope.type, Long.toString(entity), null, null), actor, null, null);
    }

    public record CensusPreview(String jobId,String scanId,String observedShelf,String targetArchiveId,
                                int reviewRevision,String confirmationToken) {}
    private record CensusOrigin(long eventId,int revision,long shelf) {}
    private record CensusProposal(CensusOrigin origin,Source source,Candidate candidate,CensusPreview preview) {}

    private void requireCensusEnabled() {
        if(!censusRepairEnabled || !enabled || readiness.isReadOnly() || maintenance.isEnabled())
            throw new BusinessException(503,"普查工单申请已关闭或系统只读");
    }
    private CensusOrigin censusOrigin(long job,int scanId,boolean lock) {
        if(job<=0 || scanId<=0) throw new BusinessException(400,"无效普查工单范围");
        var rows=jdbc.queryForList("""
                SELECT h.observed_shelf,h.link_state,j.rule_version,j.status
                FROM app.mrr_scan_census_issue h JOIN app.mrr_scan_census_job j ON j.id=h.job_id
                WHERE h.job_id=? AND h.scan_id=?
                """+(lock?" FOR UPDATE OF h NOWAIT":""),job,scanId);
        if(rows.isEmpty()) throw new BusinessException(404,"历史影像异常不存在");
        var h=rows.getFirst();
        if(!"COMPLETED".equals(h.get("status")) || !Integer.valueOf(1).equals(h.get("rule_version"))
                || !"UNLINKED".equals(h.get("link_state")) || !(h.get("observed_shelf") instanceof Long shelf) || shelf<=0)
            throw conflict("仅支持已完成普查中有明确上架号的未关联影像");
        var events=jdbc.queryForList("""
                SELECT id,revision,status FROM app.mrr_census_review_event
                WHERE job_id=? AND scan_id=? ORDER BY revision DESC LIMIT 1
                """,job,scanId);
        if(events.isEmpty() || !"CONFIRMED".equals(events.getFirst().get("status")))
            throw conflict("须先确认历史异常");
        var event=events.getFirst();
        return new CensusOrigin(((Number)event.get("id")).longValue(),((Number)event.get("revision")).intValue(),shelf);
    }
    private void requireCensusCandidate(int scanId,long shelf,boolean applied) {
        var rows=jdbc.queryForList("""
                SELECT c.link_state,c.candidate_state,
                    app.scan_census_observed_shelf_v1(s.bah,s.sjh,c.link_state,c.candidate_state) AS shelf
                FROM app.scan_link_census_v1(?::bigint-1,?::bigint,1) c
                JOIN app.mr_scan s ON s.id=c.scan_id
                """,scanId,scanId);
        if(rows.size()!=1 || !Objects.equals(rows.getFirst().get("shelf"),shelf)
                || !"UNIQUE_CANDIDATE".equals(rows.getFirst().get("candidate_state"))
                || !(applied?"LINKED_MATCH":"UNLINKED").equals(rows.getFirst().get("link_state")))
            throw conflict("当前上架号、关联状态或唯一候选不满足普查修复规则");
    }
    private static String confirmationToken(long job,int scanId,CensusOrigin origin,Source source,Candidate candidate) {
        try {
            String value=job+":"+scanId+":"+origin.eventId()+":"+origin.revision()+":"+origin.shelf()+":"
                +source.revision()+":"+source.fingerprint()+":"+candidate.archiveId()+":"+candidate.fingerprint();
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private CensusProposal censusProposal(long job,int scanId,boolean lock) {
        var origin=censusOrigin(job,scanId,lock);
        if(lock) lockArchive();
        var source=source(Scope.SCAN,scanId,lock);
        if(source.archiveId()!=null) throw conflict("记录已有主档关联");
        requireCensusCandidate(scanId,origin.shelf(),false);
        // Retain the original repair engine's stricter candidate checks as well.
        var candidate=uniqueCandidate(source);
        requireRestorableLink(source);
        var preview=new CensusPreview(Long.toString(job),Integer.toString(scanId),Long.toString(origin.shelf()),
                Long.toString(candidate.archiveId()),origin.revision(),confirmationToken(job,scanId,origin,source,candidate));
        return new CensusProposal(origin,source,candidate,preview);
    }
    @Transactional(readOnly=true,timeout=5,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CensusPreview previewCensus(long job,int scanId) {
        var actor=com.weepwood.imgapi.utils.AuthContext.getCurrentUser();
        if(actor==null || actor.getId()==null) throw new BusinessException(401,"请先登录");
        medicalAccess.require(actor.getId(),"system:manage","record:manage");
        requireCensusEnabled();
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        return censusProposal(job,scanId,false).preview();
    }
    @Transactional(timeout=5)
    public Order proposeCensus(long job,int scanId,String token,long actor) {
        requireCensusEnabled();
        guard(actor);
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
        if(token==null || !token.matches("[0-9a-f]{64}")) throw new BusinessException(400,"需要当前候选确认令牌");
        requireCensusWriteTransaction();
        var proposal=censusProposal(job,scanId,true);
        if(!proposal.preview().confirmationToken().equals(token)) throw conflict("当前候选或复核证据已变化，请重新预览");
        // No automatic recurrence or supersession from a census observation.
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM app.mrr_data_quality_repair_order
                WHERE entity_type='mr_scan' AND entity_id=? AND status IN ('PROPOSED','APPROVED','APPLIED','VERIFIED'))
                """,Boolean.class,scanId))) throw conflict("该记录已有有效修复工单");
        requireCensusEnabled();
        Long id=jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_repair_order(scan_id,target_archive_id,source_fingerprint,target_fingerprint,
                    status,proposed_by,entity_type,entity_id,census_job_id,census_review_event_id)
                VALUES (?,?,?,?,'PROPOSED',?,'mr_scan',?,?,?) RETURNING id
                """,Long.class,scanId,proposal.candidate().archiveId(),proposal.source().fingerprint(),
                proposal.candidate().fingerprint(),actor,scanId,job,proposal.origin().eventId());
        return audit(new Order(id, null, scanId, proposal.candidate().archiveId(), "PROPOSED", actor, null,
                null, "mr_scan", Integer.toString(scanId), Long.toString(job), Long.toString(proposal.origin().eventId())),
                actor, null, null);
    }

    // Internal patient governance. No patient write controller entry is provided.
    private record PatientEvidence(long targetId,String fingerprint,int ruleVersion) {}
    private record PatientReviewOrigin(java.util.UUID ref,String fingerprint,int ruleVersion) {}

    private void requirePatientReview(long actor) {
        guardPatientReview(actor);
        requirePatientTransaction();
    }

    private void guardPatientReview(long actor) {
        guard(actor);
        if (!patientReviewEnabled) throw new BusinessException(503,"患者关联复核已关闭");
    }

    private void requirePatientTransaction() {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                || !"read committed".equals(jdbc.queryForObject("SHOW transaction_isolation",String.class))) {
            throw conflict("患者复核需要 READ COMMITTED 事务");
        }
    }

    private void lockPatientEvidence() { lockPatientEvidence(false); }

    private void lockPatientEvidence(boolean writingLink) {
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
        // Freeze every writer in the bounded evidence domain, including new competing rows.
        // Never wait for a long import or hold these locks across human interaction.
        jdbc.execute("LOCK TABLE app.mr_archive IN SHARE MODE NOWAIT");
        jdbc.execute("LOCK TABLE app.mr_patient IN "+(writingLink?"SHARE ROW EXCLUSIVE":"SHARE")+" MODE NOWAIT");
        jdbc.execute("LOCK TABLE app.mr_statistics, app.mr_archive_box_record, app.mrr_shelf_registration_event, "
                +"app.mrr_patient_review_revocation IN SHARE MODE NOWAIT");
    }

    private PatientEvidence patientEvidence(int patientId,long expectedTarget) {
        return patientSnapshot(patientId,expectedTarget,false);
    }

    private PatientEvidence patientSnapshot(int patientId,long expectedTarget,boolean linked) {
        var rows=jdbc.queryForList("SELECT * FROM app.archive_patient_link_snapshot_v1(?,?)",
                patientId,linked?expectedTarget:null);
        if (rows.size()!=1) throw conflict("患者关联候选不存在");
        var row=rows.getFirst();
        if (!(linked?"LINKED_SNAPSHOT_CANDIDATE":"SNAPSHOT_CANDIDATE").equals(row.get("evidence_state"))
                || !(row.get("candidate_archive_id") instanceof Number target)
                || target.longValue()!=expectedTarget
                || !Integer.valueOf(1).equals(row.get("rule_version"))
                || !(row.get("evidence_fingerprint") instanceof String fingerprint)
                || !fingerprint.matches("[0-9a-f]{64}")) {
            throw conflict("当前患者关联候选不满足复核条件，请重新检查");
        }
        return new PatientEvidence(target.longValue(),fingerprint,1);
    }

    private static void requirePatientReviewRef(long target,java.util.UUID ref) {
        if (target<=0 || ref==null || new java.util.UUID(0,0).equals(ref))
            throw new BusinessException(400,"需要有效目标及复核引用");
    }

    // An attestation records a human claim; it does not authenticate the external artifact.
    @Transactional(timeout = 5)
    public java.util.UUID attestPatientReviewMaterial(int patientId,long expectedTarget,
            java.util.UUID artifactRef,String artifactSha256,long actor) {
        requirePatientReview(actor);
        requirePatientReviewRef(expectedTarget,artifactRef);
        if (patientId<=0 || artifactSha256==null || !artifactSha256.matches("[0-9a-f]{64}"))
            throw new BusinessException(400,"无效患者复核材料");
        lockPatientEvidence();
        var evidence=patientEvidence(patientId,expectedTarget);
        var id=java.util.UUID.randomUUID();
        updateOne("""
                INSERT INTO app.mrr_patient_review_material(id,patient_id,target_archive_id,evidence_fingerprint,
                    evidence_rule_version,artifact_ref,artifact_sha256,attested_by)
                VALUES (?,?,?,?,?,?,?,?)
                """,id,patientId,expectedTarget,evidence.fingerprint(),evidence.ruleVersion(),artifactRef,artifactSha256,actor);
        return id;
    }

    @Transactional(timeout = 5)
    public void revokePatientReviewMaterial(java.util.UUID materialId,long actor) {
        // Revocation remains available when the patient review feature is disabled.
        guard(actor);
        requirePatientReviewRef(1,materialId);
        int updated=jdbc.update("""
                INSERT INTO app.mrr_patient_review_revocation(material_id,revoked_by)
                SELECT id,? FROM app.mrr_patient_review_material WHERE id=?
                ON CONFLICT(material_id) DO NOTHING
                """,actor,materialId);
        if (updated!=1) throw conflict("复核材料不存在或已撤销");
    }

    private void requireCurrentPatientMaterial(java.util.UUID ref,int patientId,long targetId,
            long attester,PatientEvidence evidence) {
        var rows=jdbc.queryForList("""
                SELECT m.attested_by,m.evidence_fingerprint,m.evidence_rule_version,
                    EXISTS(SELECT 1 FROM app.mrr_patient_review_revocation r WHERE r.material_id=m.id) AS revoked
                FROM app.mrr_patient_review_material m
                WHERE m.id=? AND m.patient_id=? AND m.target_archive_id=?
                """,ref,patientId,targetId);
        if (rows.size()!=1) throw conflict("复核材料未登记或不属于当前患者和目标");
        var material=rows.getFirst();
        if (((Number)material.get("attested_by")).longValue()!=attester)
            throw conflict("申请人必须为材料核实人");
        if (Boolean.TRUE.equals(material.get("revoked"))) throw conflict("复核材料已撤销");
        if (!Integer.valueOf(evidence.ruleVersion()).equals(material.get("evidence_rule_version"))
                || !evidence.fingerprint().equals(material.get("evidence_fingerprint")))
            throw conflict("患者关联证据已变化，请重新核实材料");
    }

    @Transactional(timeout = 5)
    public Order proposePatientReview(int patientId,long expectedTarget,java.util.UUID reviewRef,long actor) {
        requirePatientReview(actor);
        requirePatientReviewRef(expectedTarget,reviewRef);
        if (patientId<=0) throw new BusinessException(400,"无效患者记录");
        lockPatientEvidence();
        var evidence=patientEvidence(patientId,expectedTarget);
        requireCurrentPatientMaterial(reviewRef,patientId,expectedTarget,actor,evidence);
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM app.mrr_data_quality_repair_order
                WHERE entity_type='mr_patient' AND entity_id=? AND status IN ('PROPOSED','APPROVED','APPLIED','VERIFIED'))
                """,Boolean.class,patientId))) throw conflict("该记录已有有效修复工单");
        String sourceFingerprint=jdbc.queryForObject("""
                SELECT encode(sha256(convert_to((to_jsonb(p)-'archive_id')::text,'UTF8')),'hex')
                FROM app.mr_patient p WHERE id=?
                """,String.class,patientId);
        Long id=jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_repair_order(target_archive_id,source_fingerprint,target_fingerprint,
                    status,proposed_by,entity_type,entity_id,patient_review_ref,patient_evidence_fingerprint,
                    patient_evidence_rule_version,patient_material_ref)
                VALUES (?,?,?,'PROPOSED',?,'mr_patient',?,?,?,?,?) RETURNING id
                """,Long.class,evidence.targetId(),sourceFingerprint,target(expectedTarget).fingerprint(),
                actor,patientId,reviewRef,evidence.fingerprint(),evidence.ruleVersion(),reviewRef);
        return audit(new Order(id, null, null, evidence.targetId(), "PROPOSED", actor, null,
                null, "mr_patient", Integer.toString(patientId), null, null), actor, null, null);
    }

    @Transactional(timeout = 5)
    public Order approvePatientReview(long id,long expectedTarget,java.util.UUID reviewRef,long actor) {
        requirePatientReview(actor);
        requirePatientReviewRef(expectedTarget,reviewRef);
        State s=state(id,true);
        require(s,"PROPOSED");
        if (!isPatient(s)) throw conflict("仅支持患者复核工单");
        if (s.order().proposedBy()==actor) throw conflict("审批人与提交人必须不同");
        if (s.order().targetArchiveId()!=expectedTarget) throw conflict("目标候选不一致");
        var origin=patientOrigin(id);
        if (!reviewRef.equals(origin.ref())) throw conflict("复核引用不一致");
        lockPatientEvidence();
        var current=patientEvidence(Integer.parseInt(s.order().entityId()),expectedTarget);
        if (current.ruleVersion()!=origin.ruleVersion() || !current.fingerprint().equals(origin.fingerprint()))
            throw conflict("患者关联证据已变化，请取消后重新申请");
        requireCurrentPatientMaterial(reviewRef,Integer.parseInt(s.order().entityId()),expectedTarget,
                s.order().proposedBy(),current);
        return markApproved(s.order(),actor);
    }

    private void requirePatientExecution(long actor) {
        guardPatientReview(actor);
        if (!patientLinkExecutionEnabled) throw new BusinessException(503,"患者正式关联执行已关闭");
        requirePatientTransaction();
    }

    // Attempt evidence is independent of the transactional work-order state events.
    // No FK to a locked order: the independent transaction must not wait on the business transaction.
    private void admitPatientAttempt(long order,long actor,String action) {
        var correlation=java.util.UUID.randomUUID();
        var auditTx=new org.springframework.transaction.support.TransactionTemplate(patientAuditManager);
        auditTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        auditTx.setTimeout(3);
        try {
            auditTx.executeWithoutResult(tx->{
                if(jdbc.update("""
                    INSERT INTO app.mrr_patient_execution_attempt(correlation_id,phase,order_id,actor_id,action,observation)
                    VALUES (?,'INTENT',?,?,?,'ADMITTED')
                    """,correlation,order,actor,action)!=1) throw new IllegalStateException("attempt admission not confirmed");
            });
        } catch(RuntimeException failure) {
            patientAuditLog.error("Patient execution intent unavailable: correlation={}, errorType={}",correlation,failure.getClass().getSimpleName());
            throw new BusinessException(503,"患者执行审计暂不可用");
        }
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    String observation=switch(status) {
                        case STATUS_COMMITTED -> "COMMITTED";
                        case STATUS_ROLLED_BACK -> "ROLLED_BACK";
                        default -> "UNKNOWN";
                    };
                    try {
                        auditTx.executeWithoutResult(tx->{
                            if(jdbc.update("""
                                INSERT INTO app.mrr_patient_execution_attempt(correlation_id,phase,order_id,actor_id,action,observation)
                                VALUES (?,'OUTCOME',?,?,?,?)
                                """,correlation,order,actor,action,observation)!=1) throw new IllegalStateException("attempt outcome not confirmed");
                        });
                    } catch(RuntimeException failure) {
                        patientAuditLog.error("Patient execution outcome unavailable: correlation={}, errorType={}",correlation,failure.getClass().getSimpleName());
                    }
                }
            });
    }

    private record PatientRow(Long archiveId,String fingerprint,String revision) {}

    private PatientRow patientRow(int patientId) {
        return jdbc.query("""
                SELECT archive_id,encode(sha256(convert_to((to_jsonb(p)-'archive_id')::text,'UTF8')),'hex'),
                    p.xmin::text FROM app.mr_patient p WHERE id=?
                """,(rs,n)->new PatientRow(rs.getObject(1,Long.class),rs.getString(2),rs.getString(3)),patientId)
                .stream().findFirst().orElseThrow(()->conflict("患者记录不存在"));
    }

    private PatientReviewOrigin patientOrigin(long id) {
        var origin=jdbc.queryForObject("""
                SELECT patient_material_ref,patient_evidence_fingerprint,patient_evidence_rule_version
                FROM app.mrr_data_quality_repair_order WHERE id=?
                """,(rs,n)->new PatientReviewOrigin(rs.getObject(1,java.util.UUID.class),rs.getString(2),rs.getInt(3)),id);
        if (origin==null || origin.ref()==null) throw conflict("旧工单未绑定复核材料，请取消后重新申请");
        return origin;
    }

    private int patientEntity(State s) {
        if (!isPatient(s)) throw conflict("仅支持患者关联工单");
        return Integer.parseInt(s.order().entityId());
    }

    private void requireUnchangedAppliedPatient(State s,int patientId) {
        var current=patientSnapshot(patientId,s.order().targetArchiveId(),true);
        var stored=jdbc.queryForObject("SELECT patient_applied_fingerprint FROM app.mrr_data_quality_repair_order WHERE id=?",
                String.class,s.order().id());
        var row=patientRow(patientId);
        if (!current.fingerprint().equals(stored) || !Objects.equals(row.archiveId(),s.order().targetArchiveId())
                || !row.revision().equals(s.appliedRevision()))
            throw conflict("已关联证据发生变化，请通过异常治理复核");
    }

    // The original approver must explicitly reconfirm the reviewed material.
    // This is an attestation, not verification of the authenticity of the external document.
    @Transactional(timeout = 5)
    public Order executePatientLink(long id,long expectedTarget,java.util.UUID materialRef,String artifactSha256,long actor) {
        requirePatientExecution(actor);
        requirePatientReviewRef(expectedTarget,materialRef);
        if (artifactSha256==null || !artifactSha256.matches("[0-9a-f]{64}"))
            throw new BusinessException(400,"无效复核材料摘要");
        admitPatientAttempt(id,actor,"EXECUTE");
        State s=state(id,true);
        int patientId=patientEntity(s);
        require(s,"APPROVED");
        if (!s.fresh() || !Objects.equals(s.order().approvedBy(),actor)) throw conflict("审批已过期或执行者不是审批人");
        if (s.order().targetArchiveId()!=expectedTarget) throw conflict("目标候选不一致");
        var origin=patientOrigin(id);
        if (!origin.ref().equals(materialRef)) throw conflict("复核材料引用不一致");
        lockPatientEvidence(true);
        var pre=patientEvidence(patientId,expectedTarget);
        if (pre.ruleVersion()!=origin.ruleVersion() || !pre.fingerprint().equals(origin.fingerprint()))
            throw conflict("患者关联证据已变化，请取消后重新申请");
        requireCurrentPatientMaterial(materialRef,patientId,expectedTarget,s.order().proposedBy(),pre);
        if (!artifactSha256.equals(jdbc.queryForObject("SELECT artifact_sha256 FROM app.mrr_patient_review_material WHERE id=?",
                String.class,materialRef))) throw conflict("复核材料摘要不一致");
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT approved_at>clock_timestamp()-interval '24 hours'
                FROM app.mrr_data_quality_repair_order WHERE id=?
                """,Boolean.class,id))) throw conflict("审批已过期");
        var before=patientRow(patientId);
        if (before.archiveId()!=null || jdbc.update("""
                UPDATE app.mr_patient SET archive_id=? WHERE id=? AND archive_id IS NULL
                """,expectedTarget,patientId)!=1) throw conflict("患者关联执行冲突");
        var after=patientRow(patientId);
        if (!Objects.equals(after.archiveId(),expectedTarget) || !after.fingerprint().equals(before.fingerprint()))
            throw conflict("患者来源字段发生非预期变化");
        var linked=patientSnapshot(patientId,expectedTarget,true);
        updateOne("""
                UPDATE app.mrr_data_quality_repair_order SET status='APPLIED',applied_revision=?,
                    patient_applied_fingerprint=?,updated_at=clock_timestamp() WHERE id=?
                """,after.revision(),linked.fingerprint(),id);
        return audit(s.order(),actor,"APPLIED",null,expectedTarget);
    }

    @Transactional(timeout = 5)
    public Order verifyPatientLink(long id,long actor) {
        requirePatientExecution(actor);
        admitPatientAttempt(id,actor,"VERIFY");
        State s=state(id,true);
        int patientId=patientEntity(s);
        require(s,"APPLIED");
        if (Objects.equals(s.order().approvedBy(),actor)) throw conflict("复验人与执行人必须不同");
        lockPatientEvidence();
        requireUnchangedAppliedPatient(s,patientId);
        var origin=patientOrigin(id);
        requireCurrentPatientMaterial(origin.ref(),patientId,s.order().targetArchiveId(),s.order().proposedBy(),
                new PatientEvidence(s.order().targetArchiveId(),origin.fingerprint(),origin.ruleVersion()));
        change(id,"VERIFIED");
        return audit(s.order(),actor,"VERIFIED",s.order().targetArchiveId(),s.order().targetArchiveId());
    }

    @Transactional(timeout = 5)
    public Order compensatePatientLink(long id,long actor) {
        // A revoked material or disabled execution feature must not prevent a safe unlink.
        guard(actor);
        requirePatientTransaction();
        admitPatientAttempt(id,actor,"COMPENSATE");
        State s=state(id,true);
        int patientId=patientEntity(s);
        if (!List.of("APPLIED","VERIFIED").contains(s.order().status())) throw conflict("工单不可补偿");
        if (!Objects.equals(s.order().approvedBy(),actor)) throw conflict("仅原审批人可补偿");
        lockPatientEvidence(true);
        requireUnchangedAppliedPatient(s,patientId);
        var before=patientRow(patientId);
        long targetId=s.order().targetArchiveId();
        if (jdbc.update("UPDATE app.mr_patient SET archive_id=NULL WHERE id=? AND archive_id=?",patientId,targetId)!=1)
            throw conflict("患者关联补偿冲突");
        var after=patientRow(patientId);
        if (after.archiveId()!=null || !after.fingerprint().equals(before.fingerprint()))
            throw conflict("患者补偿结果不一致");
        patientEvidence(patientId,targetId);
        change(id,"COMPENSATED");
        return audit(s.order(),actor,"COMPENSATED",targetId,null);
    }

    private static boolean isPatient(State s) { return "mr_patient".equals(s.order().entityType()); }

    @Transactional(timeout = 5)
    public Order approve(long id, long actor) {
        guard(actor);
        State s = state(id, true);
        require(s, "PROPOSED");
        if (isPatient(s)) throw conflict("请使用专用患者复核流程");
        if (s.order().proposedBy() == actor) throw conflict("审批人与提交人必须不同");
        lockArchive();
        recheck(s, false);
        return markApproved(s.order(),actor);
    }

    private Order markApproved(Order locked,long actor) {
        long id = locked.id();
        updateOne("""
                UPDATE app.mrr_data_quality_repair_order SET status='APPROVED',approved_by=?,approved_at=clock_timestamp(),updated_at=clock_timestamp()
                WHERE id=?
                """, actor, id);
        return audit(locked, actor, "APPROVED", null, null);
    }

    @Transactional(timeout = 5)
    public Order apply(long id, long actor) {
        guard(actor);
        State s = state(id, true);
        if (isPatient(s)) throw conflict("患者正式关联尚未开放");
        require(s, "APPROVED");
        if (!s.fresh() || !Objects.equals(s.order().approvedBy(), actor)) throw conflict("审批已过期或执行者不是审批人");
        lockArchive();
        recheck(s, false);
        var o = s.order();
        Scope scope=Scope.of(o); long entity=scope.parse(o.entityId());
        int updated = jdbc.update("UPDATE "+scope.table+" SET archive_id=? WHERE id=? AND archive_id IS NULL", o.targetArchiveId(), entity);
        if (updated != 1) throw conflict("关联执行冲突");
        var after = source(scope,entity);
        if (!Objects.equals(after.archiveId(), o.targetArchiveId()) || !after.fingerprint().equals(s.sourceFingerprint()))
            throw conflict("实际执行结果与审批不一致");
        if(o.censusJobId()!=null) {
            var origin=censusOrigin(Long.parseLong(o.censusJobId()),o.scanId(),true);
            requireCensusCandidate(o.scanId(),origin.shelf(),true);
        }
        updateOne("UPDATE app.mrr_data_quality_repair_order SET status='APPLIED',applied_revision=?,updated_at=clock_timestamp() WHERE id=?", after.revision(), id);
        Order confirmed = audit(s.order(), actor, "APPLIED", null, o.targetArchiveId());
        if (scope == Scope.SCAN) ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return confirmed;
    }

    @Transactional(timeout = 5)
    public Order verify(long id, long actor) {
        guard(actor);
        State s = state(id, true);
        if (isPatient(s)) throw conflict("请使用专用患者关联复验流程");
        require(s, "APPLIED");
        lockArchive();
        recheck(s, true);
        change(id, "VERIFIED");
        return audit(s.order(), actor, "VERIFIED", s.order().targetArchiveId(), s.order().targetArchiveId());
    }

    @Transactional(timeout = 5)
    public Order cancel(long id, long actor) {
        guard(actor);
        State s = state(id, true);
        if (!List.of("PROPOSED","APPROVED").contains(s.order().status())) throw conflict("工单不可取消");
        if (s.order().proposedBy() != actor && !Objects.equals(s.order().approvedBy(), actor)) throw conflict("仅提交人或审批人可取消");
        change(id, "CANCELLED");
        return audit(s.order(), actor, "CANCELLED", null, null);
    }

    @Transactional(timeout = 5)
    public Order compensate(long id, long actor) {
        guard(actor);
        State s = state(id, true);
        if (isPatient(s)) throw conflict("请使用专用患者关联补偿流程");
        if (!List.of("APPLIED","VERIFIED").contains(s.order().status())) throw conflict("工单不可补偿");
        if (!Objects.equals(s.order().approvedBy(), actor)) throw conflict("仅原审批人可补偿");
        lockArchive();
        var o = s.order();
        Scope scope=Scope.of(o); long entity=scope.parse(o.entityId());
        Source row = source(scope,entity);
        if (!Objects.equals(row.archiveId(), o.targetArchiveId()) || !row.fingerprint().equals(s.sourceFingerprint())
                || !row.revision().equals(s.appliedRevision()) || !target(o.targetArchiveId()).fingerprint().equals(s.targetFingerprint()))
            throw conflict("关联事实已变化，禁止补偿");
        if (o.censusJobId()!=null) requireCensusWriteTransaction();
        requireRestorableLink(row);
        if (jdbc.update("UPDATE "+scope.table+" SET archive_id=NULL WHERE id=? AND archive_id=?", entity, o.targetArchiveId()) != 1)
            throw conflict("补偿冲突");
        Source after = source(scope,entity);
        if (after.archiveId() != null || !after.fingerprint().equals(s.sourceFingerprint())) throw conflict("补偿结果不一致");
        change(id, "COMPENSATED");
        Order confirmed = audit(s.order(), actor, "COMPENSATED", o.targetArchiveId(), null);
        if (scope == Scope.SCAN) ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return confirmed;
    }

    private void requireCensusWriteTransaction() {
        // The master lock cannot refresh a snapshot already taken by the calling transaction.
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                || !"read committed".equals(jdbc.queryForObject("SHOW transaction_isolation", String.class))) {
            throw conflict("普查工单写入需要 READ COMMITTED 事务");
        }
    }

    private void requireRestorableLink(Source row) {
        // Existing trigger re-resolves a NULL link. Never bypass it or create an archive as a side effect.
        if (row.sjh() != null && !row.sjh().isBlank()) throw conflict("现有上架号触发器不允许安全补偿");
        Long resolved = jdbc.queryForObject("SELECT app.resolve_archive_id(?,?,false)", Long.class, row.bah(), row.sjh());
        if (resolved != null) throw conflict("现有触发器将重新关联，无法安全恢复空关联");
    }

    private void guard(long actor) {
        if (actor <= 0) throw new BusinessException(401,"无效操作者");
        if (!enabled) throw new BusinessException(503,"修复工单已关闭");
        if (readiness.isReadOnly() || maintenance.isEnabled()) throw new BusinessException(503,"系统处于只读模式");
        medicalAccess.requireWrite(actor,"system:manage","record:manage");
    }

    private void lockArchive() {
        // Short fail-fast lock also protects against newly inserted matching archives.
        jdbc.execute("LOCK TABLE app.mr_archive IN SHARE MODE NOWAIT");
    }

    private Source source(Scope scope,long entity) { return source(scope,entity,true); }
    private Source source(Scope scope,long entity,boolean lock) {
        return jdbc.query("""
                SELECT archive_id,encode(sha256(convert_to((to_jsonb(s)-'archive_id')::text,'UTF8')),'hex') AS fingerprint,
                       s.xmin::text AS revision,bah,sjh,%s AS active
                FROM %s s WHERE id=? %s
                """.formatted(scope.active,scope.table,lock?"FOR UPDATE NOWAIT":""), (rs,n) -> new Source(rs.getObject("archive_id",Long.class),rs.getString("fingerprint"),
                rs.getString("revision"),rs.getString("bah"),rs.getString("sjh"),rs.getObject("active",Integer.class)),entity)
                .stream().findFirst().orElseThrow(() -> conflict("关联记录不存在"));
    }

    private Candidate target(long archiveId) {
        return jdbc.query("""
                SELECT id,encode(sha256(convert_to(to_jsonb(a)::text,'UTF8')),'hex') AS fingerprint
                FROM app.mr_archive a WHERE id=?
                """,(rs,n)->new Candidate(rs.getLong("id"),rs.getString("fingerprint")),archiveId)
                .stream().findFirst().orElseThrow(()->conflict("目标主档不存在"));
    }

    private Candidate uniqueCandidate(Source row) {
        String bah = row.bah() == null ? "" : row.bah().trim();
        String sjh = row.sjh() == null ? "" : row.sjh().trim();
        if (row.active()==null || row.active()==0 || !bah.matches("[0-9]+") || (!sjh.isEmpty() && !sjh.matches("[0-9]+"))
                || (com.weepwood.imgapi.utils.MedicalRecordCodeUtils.requiresSjhForBah(bah) && sjh.length()<4))
            throw conflict("记录或编号不满足安全关联规则");
        // Count the entire matching key domain up to two; never choose first among duplicates.
        List<Map<String,Object>> matches = sjh.isEmpty()
                ? jdbc.queryForList("SELECT id,bah FROM app.mr_archive WHERE app.numeric_code_key(bah)=app.numeric_code_key(?) LIMIT 2", bah)
                : jdbc.queryForList("SELECT id,bah FROM app.mr_archive WHERE app.numeric_code_key(sjh)=app.numeric_code_key(?) LIMIT 2", sjh);
        if (matches.size()!=1 || !com.weepwood.imgapi.utils.MedicalRecordCodeUtils.toSearchTerm(bah).equals(
                com.weepwood.imgapi.utils.MedicalRecordCodeUtils.toSearchTerm(Objects.toString(matches.getFirst().get("bah"),""))))
            throw conflict("候选主档不唯一或编号冲突");
        long targetId = ((Number) matches.getFirst().get("id")).longValue();
        // Keep the legacy restrictions and also check competing implicit/explicit shelf claims.
        Long canonical = jdbc.queryForObject(
                "SELECT archive_id FROM app.resolve_archive_identity_v1(?,?)",
                Long.class, row.bah(), row.sjh());
        if (!Objects.equals(canonical, targetId)) throw conflict("候选主档不唯一或编号冲突");
        return target(targetId);
    }

    private void recheck(State s, boolean applied) {
        var o=s.order();
        Scope scope=Scope.of(o);
        Source row=source(scope,scope.parse(o.entityId()));
        if (!row.fingerprint().equals(s.sourceFingerprint()) || !Objects.equals(row.archiveId(),applied?o.targetArchiveId():null)
                || (applied && !row.revision().equals(s.appliedRevision()))) throw conflict("关联记录已变化");
        if(o.censusJobId()!=null) {
            if(!applied) {
                requireCensusEnabled();
                requireCensusWriteTransaction();
            }
            var origin=censusOrigin(Long.parseLong(o.censusJobId()),o.scanId(),true);
            if(!Long.toString(origin.eventId()).equals(o.censusReviewEventId()))
                throw conflict("历史复核证据已变化");
            requireCensusCandidate(o.scanId(),origin.shelf(),applied);
        }
        Candidate c=uniqueCandidate(row);
        if (c.archiveId()!=o.targetArchiveId() || !c.fingerprint().equals(s.targetFingerprint())) throw conflict("目标主档已变化");
        if (o.censusJobId()!=null && !applied) requireRestorableLink(row);
    }

    private State state(long id, boolean lock) {
        return jdbc.query("""
                SELECT *, approved_at > clock_timestamp()-interval '24 hours' AS fresh
                FROM app.mrr_data_quality_repair_order WHERE id=?
                """+(lock?" FOR UPDATE NOWAIT":""),(rs,n)->new State(
                new Order(rs.getLong("id"),rs.getObject("issue_id",Long.class),rs.getObject("scan_id",Integer.class),rs.getLong("target_archive_id"),
                        rs.getString("status"),rs.getLong("proposed_by"),rs.getObject("approved_by",Long.class),rs.getObject("reopened_from",Long.class),rs.getString("entity_type"),rs.getString("entity_id"),rs.getString("census_job_id"),rs.getString("census_review_event_id")),
                rs.getString("source_fingerprint"),rs.getString("target_fingerprint"),rs.getString("applied_revision"),rs.getBoolean("fresh")),id)
                .stream().findFirst().orElseThrow(()->new BusinessException(404,"工单不存在"));
    }

    private void require(State s, String status) {
        if (!status.equals(s.order().status())) throw conflict("工单状态不允许当前操作");
    }

    // 关联事实、状态和事件必须一同确认，零行写入也应触发事务回滚。
    private void updateOne(String sql, Object... args) {
        if (jdbc.update(sql, args) != 1) throw conflict("工单状态或审计写入未确认");
    }

    private void change(long id, String status) {
        updateOne("UPDATE app.mrr_data_quality_repair_order SET status=?,updated_at=clock_timestamp() WHERE id=?",status,id);
    }

    private Order audit(Order locked, long actor, String action, Long before, Long after) {
        // Compare against the locked row even if the order and its prior events drift together.
        Long approver = "APPROVED".equals(action) ? Long.valueOf(actor) : locked.approvedBy();
        return audit(new Order(locked.id(), locked.issueId(), locked.scanId(), locked.targetArchiveId(), action,
                locked.proposedBy(), approver, locked.reopenedFrom(), locked.entityType(), locked.entityId(),
                locked.censusJobId(), locked.censusReviewEventId()), actor, before, after);
    }

    private Order audit(Order expected, long actor, Long before, Long after) {
        long id = expected.id();
        String action = expected.status();
        Long eventId;
        try {
            eventId = jdbc.queryForObject("""
                    INSERT INTO app.mrr_data_quality_repair_event(order_id,actor_id,action,before_archive_id,after_archive_id)
                    VALUES (?,?,?,?,?) RETURNING id
                    """, Long.class, id,actor,action,before,after);
        } catch (org.springframework.dao.IncorrectResultSizeDataAccessException failure) {
            throw conflict("工单审计写入未确认");
        }
        if (eventId == null || eventId <= 0) throw conflict("工单审计写入未确认");
        // The longest legal path has five events. The sixth row detects overflow without scanning history.
        Order order = get(id);
        List<Event> history = readEvents(id, 0, 6);
        if (!expected.equals(order) || !consistentHistory(order, history)) throw conflict("工单审计与状态不一致，操作已回滚");
        Event last = history.getLast();
        if (last.id() != eventId || last.actorId() != actor || !action.equals(last.action())
                || !Objects.equals(before, last.beforeArchiveId()) || !Objects.equals(after, last.afterArchiveId())) {
            throw conflict("工单审计与本次操作不一致，操作已回滚");
        }
        com.weepwood.imgapi.audit.RepairEventAudit.linkAfterCommit(eventId, action);
        return order;
    }

    private static boolean consistentHistory(Order order, List<Event> history) {
        String previous = "";
        boolean approved = false;
        for (Event event : history) {
            long actor = event.actorId();
            boolean approver = Objects.equals(order.approvedBy(), actor);
            boolean allowed = switch (event.action()) {
                case "PROPOSED" -> previous.isEmpty() && actor == order.proposedBy();
                case "APPROVED" -> previous.equals("PROPOSED") && approver && actor != order.proposedBy();
                case "APPLIED" -> previous.equals("APPROVED") && approver;
                case "VERIFIED" -> previous.equals("APPLIED") && (!"mr_patient".equals(order.entityType()) || !approver);
                case "COMPENSATED" -> (previous.equals("APPLIED") || previous.equals("VERIFIED")) && approver;
                // Older orders can lack the proposal or approval. Allow closing them without changing a link.
                case "CANCELLED" -> (previous.isEmpty() || previous.equals("PROPOSED") || previous.equals("APPROVED"))
                        && (actor == order.proposedBy() || approver);
                case "SUPERSEDED" -> previous.equals("VERIFIED");
                default -> false;
            };
            if (!allowed || event.orderId() != order.id() || actor <= 0) return false;
            Long before = switch (event.action()) {
                case "VERIFIED", "COMPENSATED" -> order.targetArchiveId();
                default -> null;
            };
            Long after = switch (event.action()) {
                case "APPLIED", "VERIFIED" -> order.targetArchiveId();
                default -> null;
            };
            if (!Objects.equals(event.beforeArchiveId(), before) || !Objects.equals(event.afterArchiveId(), after)) return false;
            approved |= event.action().equals("APPROVED");
            previous = event.action();
        }
        return !history.isEmpty() && previous.equals(order.status())
                && (previous.equals("CANCELLED") || approved == (order.approvedBy() != null));
    }

    private static BusinessException conflict(String message) { return new BusinessException(409,message); }
}
