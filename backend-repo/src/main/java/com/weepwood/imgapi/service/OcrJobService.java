package com.weepwood.imgapi.service;

import com.weepwood.imgapi.service.OcrWrite.MissedWrite;
import static com.weepwood.imgapi.service.OcrWrite.requireWrite;

import com.weepwood.imgapi.security.MedicalAccess;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.ocr.OcrModels.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class OcrJobService {
    private final OcrMapper mapper; private final ScanMapper scans; private final MedicalAccess access;
    private final OcrEngine engine; private final OcrInput input; private final SystemSettingService settings;
    private final TransactionTemplate transactions;
    private final ClassificationService classification;
    private final OcrLoadGuard loadGuard;
    public OcrJobService(OcrMapper mapper, ScanMapper scans, MedicalAccess access, OcrEngine engine,
                         OcrInput input, SystemSettingService settings, TransactionTemplate transactions,ClassificationService classification,OcrLoadGuard loadGuard) {
        this.mapper=mapper; this.scans=scans; this.access=access; this.engine=engine;
        this.input=input; this.settings=settings; this.transactions=transactions;
        this.classification=classification;
        this.loadGuard=loadGuard;
    }
    public boolean enabled() { return "true".equalsIgnoreCase(settings.getSetting("ocrEnabled")); }
    public JobView create(AuthSession session, Long archive, Create request) {
        AuthSession initial=access.require(session==null?null:session.getId(), "record:read", "ocr:run");
        if (!enabled()) throw new BusinessException(409,"OCR 尚未启用");
        if (archive==null || archive<=0 || request==null || request.idempotencyKey()==null
                || !request.idempotencyKey().matches("[A-Za-z0-9._:-]{1,128}")) throw new BusinessException(400,"OCR 任务参数无效");
        Config config=configuration();
        try {
            return transactions.execute(tx -> {
                AuthSession actor=access.requireWrite(initial.getId(),"record:read","ocr:run");
                if (!mapper.creationLock()) throw new BusinessException(429,"OCR 队列繁忙，请稍后重试");
                if (!mapper.ruleSnapshotLock()) throw new BusinessException(409,"规则正在发布，请稍后重试");
                Job existing=mapper.idempotent(actor.getId(),request.idempotencyKey());
                if (existing!=null) {
                    if (!archive.equals(existing.getArchiveId()) || !Objects.equals(request.scanId(),existing.getSelectedScanId()))
                        throw new BusinessException(409,"幂等键已用于其他 OCR 范围");
                    return JobView.from(existing);
                }
                if (mapper.queued()>=100) throw new BusinessException(429,"OCR 队列已满");
                List<Integer> candidates=mapper.candidates(archive,request.scanId());
                if (candidates.isEmpty()) throw new BusinessException(409,"没有关联校验通过的未分类有效影像");
                if (candidates.size()>10000) throw new BusinessException(400,"单任务最多 10000 页，请使用历史批次");
                Job job=new Job(); job.setId(UUID.randomUUID().toString()); job.setArchiveId(archive);
                job.setOwnerUserId(actor.getId()); job.setCreatedBy(actor.getUsername()); job.setStatus("PENDING");
                job.setIdempotencyKey(request.idempotencyKey()); job.setSelectedScanId(request.scanId());
                job.setConfigSnapshot(json(config));
                job.setRuleSetVersion(Objects.requireNonNullElse(mapper.ruleVersion(),"none"));
                job.setLexiconVersion(Objects.requireNonNullElse(mapper.lexiconVersion(),"none"));
                register(mapper,job,candidates);
                return JobView.from(job);
            });
        } catch (DuplicateKeyException e) { throw new BusinessException(409,"该病案已有活动 OCR 任务"); }
    }
    /** 单病案和批次均在调用方事务内登记，任一步少写都不能提交计划或推进游标。 */
    static void register(OcrMapper queue, Job job, List<Integer> pages) {
        if (pages.isEmpty() || queue.insert(job)!=1
                || queue.insertItems(job.getId(),pages)!=pages.size()
                || queue.planned(job.getId(),pages.size())!=1) {
            throw new DataIntegrityViolationException("OCR job registration incomplete");
        }
        job.setPlannedCount(pages.size());
    }

    public Job owned(AuthSession session,String id,String permission) {
        AuthSession actor=access.require(session==null?null:session.getId(),"record:read",permission);
        return requireOwner(actor, mapper.job(id));
    }
    private Job requireOwner(AuthSession actor, Job job) {
        if (job==null) throw new BusinessException(404,"OCR 任务不存在");
        if (!actor.isAdmin() && !actor.getId().equals(job.getOwnerUserId())) throw new BusinessException(403,"无权访问此任务");
        return job;
    }
    public JobView cancel(AuthSession session,String id) {
        return transactions.execute(tx -> {
            AuthSession actor=access.requireWrite(session==null?null:session.getId(),"record:read","ocr:run");
            Job job=requireOwner(actor,mapper.lock(id));
            if (!"PENDING".equals(job.getStatus()) && !"RUNNING".equals(job.getStatus())) return JobView.from(job);
            if (mapper.cancel(id)!=1) throw new BusinessException(409,"取消请求未写入，请刷新核对任务状态");
            Job confirmed=requireOwner(actor,mapper.job(id));
            if (!confirmed.isCancelRequested() || !"CANCEL_REQUESTED".equals(confirmed.getStatus()))
                throw new BusinessException(409,"取消状态未确认，请刷新核对任务状态");
            return JobView.from(confirmed);
        });
    }
    public List<JobView> jobs(AuthSession session,Long archive) {
        AuthSession actor=access.require(session==null?null:session.getId(),"record:read","ocr:read");
        return mapper.jobs(archive).stream().filter(j -> actor.isAdmin()||actor.getId().equals(j.getOwnerUserId())).map(JobView::from).toList();
    }
    public List<ClassificationService.SuggestionView> suggestions(AuthSession session, String id, long after) {
        owned(session, id, "classification:read");
        return classification.suggestions(id, after);
    }

    public List<Item> items(AuthSession session,String id,int after,int limit) {
        owned(session,id,"ocr:read"); return mapper.items(id,Math.max(0,after),Math.min(50,Math.max(1,limit)));
    }
    public FactView fact(AuthSession session,Integer scan,boolean full) {
        access.require(session==null?null:session.getId(),"record:read",full?"ocr:text-read":"ocr:read");
        var image=scans.findById(scan);
        if (image==null || image.getArchiveId()==null || !mapper.belongs(scan,image.getArchiveId()))
            throw new BusinessException(404,"没有有效关联影像");
        Fact fact=mapper.factForCurrentArchive(scan,image.getArchiveId());
        return fact==null?new FactView(scan,image.getArchiveId(),"PENDING",null,null,null,null,null,null):fact.view(full);
    }
    /** Claims one page, keeping database transactions out of file IO and inference. */
    public void runOne() {
        if (!enabled()) return;
        String token=UUID.randomUUID().toString(); Job job=mapper.claimEligible(token,loadGuard.allowed());
        if (job==null) return;
        Item item=null;
        try {
            if (job.isCancelRequested()) { finish(job,token,null,"CANCELLED"); return; }
            requireJobOwner(job);
            item=mapper.next(job.getId());
            if (item==null) { finish(job,token,null,null); return; }
            if (mapper.processing(job.getId(),item.getScanId(),token)!=1) {
                finish(job,token,null,null);
                return;
            }
            var scan=scans.findById(item.getScanId());
            if (scan==null || !Integer.valueOf(0).equals(scan.getBtype()) || !mapper.belongs(item.getScanId(),job.getArchiveId())) {
                finish(job,token,item,"SKIPPED"); return;
            }
            Config config=OcrProtocol.JSON.readValue(job.getConfigSnapshot(),Config.class);
            if (!config.fingerprint().equals(engine.fingerprint(config.profile()))) throw new OcrFailure("MODEL_INVALID");
            final String jobId=job.getId();
            try (var prepared=input.prepare(item.getScanId(),()->!enabled()||!mapper.alive(jobId,token))) {
                requireJobOwner(job);
                Fact observed = mapper.factForCurrentArchive(item.getScanId(), job.getArchiveId());
                Fact fact = observed;
                if (!reusable(observed, prepared.hash(), config)) {
                    var result=engine.recognize(config.profile(),prepared.path(),config.timeout(),config.maxOutput(),()->!enabled()||!mapper.alive(jobId,token));
                    fact=new Fact(); fact.setScanId(item.getScanId()); fact.setArchiveId(job.getArchiveId());
                    fact.setResultVersion(UUID.randomUUID().toString()); fact.setContentHash(prepared.hash());
                    fact.setModelChecksum(config.fingerprint()); fact.setEngineVersion(result.engineVersion());
                    fact.setPreprocessingVersion("rgb-exif-v1"); fact.setOcrText(result.text()); fact.setLinesJson(json(result.lines()));
                    fact.setConfidence(result.confidence()); fact.setImageWidth(result.width()); fact.setImageHeight(result.height());
                    fact.setStatus(config.meetsThreshold(fact.getConfidence()) ? "SUCCEEDED" : "LOW_CONFIDENCE");
                }
                saveThenClassify(job, token, item, observed, fact, config);
            }
        } catch (MissedWrite | org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException persistence) {
            throw persistence;
        } catch (Exception failure) {
            String code=failure instanceof OcrFailure f?f.code():failure instanceof BusinessException?"AUTH_REVOKED":"OCR_FAILED";
            finish(job,token,item,code);
        }
    }
    public Config configuration() {
        if(!enabled()) throw new BusinessException(409,"OCR 尚未启用");
        String profile=settings.getSetting("ocrProfile");
        return new Config(profile,engine.fingerprint(profile),integer("ocrPageTimeoutSeconds",30,5,300),
                integer("ocrMaxOutputBytes",4194304,65536,16777216),decimal("ocrLowConfidenceThreshold",0.7));
    }
    private void finish(Job job,String token,Item item,String failure) {
        transactions.executeWithoutResult(tx -> {
            if (!lockCurrentStage(job,token)) return;
            if ("CANCELLED".equals(failure) && item!=null) {
                requireWrite(mapper.requeueInterrupted(job.getId(),item.getScanId()));
            }
            else if (item!=null) {
                if (failure!=null && new OcrFailure(failure).retryable() && item.getAttempts()<2) {
                    requireWrite(mapper.retry(job.getId(),item.getScanId(),failure));
                } else requireWrite(mapper.complete(job.getId(),item.getScanId(),"SKIPPED".equals(failure)?"SKIPPED":"FAILED","FAILED",null,failure));
            } else if ("AUTH_REVOKED".equals(failure)) { requireWrite(mapper.cancel(job.getId())); mapper.cancelItems(job.getId()); }
            requireWrite(mapper.release(job.getId(),token));
        });
    }
    private static boolean reusable(Fact fact, String hash, Config config) {
        return fact != null && hash.equals(fact.getContentHash()) && config.fingerprint().equals(fact.getModelChecksum())
                && "rgb-exif-v1".equals(fact.getPreprocessingVersion())
                && fact.getResultVersion() != null && !fact.getResultVersion().isBlank() && fact.getConfidence() != null
                && ("SUCCEEDED".equals(fact.getStatus()) || "LOW_CONFIDENCE".equals(fact.getStatus()));
    }

    private static boolean sameRevision(Fact current, Fact observed) {
        return current != null && Objects.equals(current.getArchiveId(), observed.getArchiveId())
                && Objects.equals(current.getResultVersion(), observed.getResultVersion())
                && Objects.equals(current.getContentHash(), observed.getContentHash())
                && Objects.equals(current.getModelChecksum(), observed.getModelChecksum())
                && Objects.equals(current.getStatus(), observed.getStatus());
    }

    private void saveThenClassify(Job job, String token, Item item, Fact observed, Fact fact, Config config) {
        boolean saved=Boolean.TRUE.equals(transactions.execute(tx->{
            requireJobOwnerWrite(job);
            if(!lockCurrentStage(job,token)) return false;
            if(!mapper.belongs(item.getScanId(),job.getArchiveId())) throw new OcrFailure("SOURCE_CHANGED");
            Fact old=mapper.lockFact(item.getScanId());
            // 读源与推理在事务外。期间若已有新结果，当前任务不得覆盖或归档它。
            if (observed == null ? old != null && Objects.equals(old.getArchiveId(), job.getArchiveId())
                    : !sameRevision(old, observed)) {
                throw new OcrFailure("SOURCE_CHANGED");
            }
            if(old==null || !Objects.equals(old.getResultVersion(),fact.getResultVersion())) {
                if (old != null && old.getOcrText() != null) {
                    requireWrite(mapper.archiveFact(item.getScanId(),UUID.randomUUID().toString()));
                }
                requireWrite(mapper.saveFact(fact));
            }
            // Keep PROCESSING until classification completes: a crash reuses this committed OCR version.
            return true;
        }));
        if(!saved) return;
        boolean confident = config.confident(fact);
        String ocrStatus = confident ? "SUCCEEDED" : "LOW_CONFIDENCE";
        try {
            transactions.executeWithoutResult(tx->{
                boolean authorized=classificationAuthorization(job);
                if(!lockCurrentStage(job,token)) return;
                if(!validateClassificationInput(job,token,item,fact,authorized)) return;
                requireWrite(mapper.complete(job.getId(), item.getScanId(), confident ? "NO_MATCH" : "LOW_CONFIDENCE",
                        ocrStatus, fact.getResultVersion(), null));
                classification.classify(job, item, fact, confident);
                requireWrite(mapper.release(job.getId(),token));
            });
        } catch (MissedWrite | org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException persistence) {
            throw persistence;
        } catch (Exception failure) {
            transactions.executeWithoutResult(tx->{
                boolean authorized=classificationAuthorization(job);
                if(!lockCurrentStage(job,token)) return;
                if(!validateClassificationInput(job,token,item,fact,authorized)) return;
                requireWrite(mapper.complete(job.getId(), item.getScanId(), "NO_MATCH", ocrStatus,
                        fact.getResultVersion(), "CLASSIFICATION_FAILED"));
                requireWrite(mapper.release(job.getId(),token));
            });
        }
    }
    /** Under the job row lock, only its current claimant may settle cancellation.
     * Cancellation is monotonic; even an expired but not replaced claim may settle it,
     * but no expired claim can publish a classification result. */
    private boolean lockCurrentStage(Job job,String token) {
        Job current=mapper.lock(job.getId());
        if(current==null || !token.equals(current.getLeaseToken())) return false;
        if(current.isCancelRequested()) {
            mapper.cancelItems(job.getId());
            requireWrite(mapper.release(job.getId(),token));
            return false;
        }
        return mapper.alive(job.getId(),token);
    }
    /** Revalidate the committed OCR fact and durable owner authorization in the classification transaction. */
    private boolean classificationAuthorization(Job job) {
        try { requireJobOwnerWrite(job); return true; }
        catch (BusinessException denied) { return false; }
    }

    private boolean validateClassificationInput(Job job,String token,Item item,Fact fact,boolean authorized) {
        String failure=authorized?null:"AUTH_REVOKED";
        if (failure==null) {
            Fact current=mapper.factForCurrentArchive(item.getScanId(),job.getArchiveId());
            if (!sameRevision(current, fact)) {
                failure="SOURCE_CHANGED";
            }
        }
        if (failure==null) return true;
        requireWrite(mapper.complete(job.getId(),item.getScanId(),"FAILED","FAILED",null,failure));
        requireWrite(mapper.release(job.getId(),token));
        return false;
    }
    private void requireJobOwner(Job job) {
        if(job.getBatchId()==null) access.require(job.getOwnerUserId(),"record:read","ocr:run");
        else access.require(job.getOwnerUserId(),"record:read","ocr:run","ocr:batch-run");
    }
    private void requireJobOwnerWrite(Job job) {
        if(job.getBatchId()==null) access.requireExecutionWrite(job.getOwnerUserId(),"record:read","ocr:run");
        else access.requireExecutionWrite(job.getOwnerUserId(),"record:read","ocr:run","ocr:batch-run");
    }
    private int integer(String key,int fallback,int min,int max) {
        try { return Math.max(min,Math.min(max,Integer.parseInt(settings.getSetting(key)))); } catch (Exception e) { return fallback; }
    }
    private double decimal(String key,double fallback) {
        try { double value=Double.parseDouble(settings.getSetting(key)); return Double.isFinite(value)?Math.max(0,Math.min(1,value)):fallback; } catch(Exception e) { return fallback; }
    }
    private String json(Object value) {
        try { return OcrProtocol.JSON.writeValueAsString(value); } catch(Exception e) { throw new OcrFailure("INVALID_RESPONSE"); }
    }
}
