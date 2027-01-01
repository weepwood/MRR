package com.weepwood.imgapi.service;

import com.weepwood.imgapi.security.MedicalAccess;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.OcrBatchMapper;
import com.weepwood.imgapi.mapper.OcrBatchMapper.*;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.ocr.OcrModels.Job;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

@Service
public class OcrBatchService {
    public record Request(int afterId,int upperId,int maxPages,String idempotencyKey,boolean autoApply,String policyChecksum) {
        public Request(int afterId,int upperId,int maxPages,String idempotencyKey,boolean autoApply) {this(afterId,upperId,maxPages,idempotencyKey,autoApply,null);}
    }
    public record Preview(int eligibleInLimit,int upperId,boolean truncated,String readiness,boolean autoAvailable,String policyChecksum,List<Integer> autoTypes) {}
    public record View(String id,String status,int afterId,int upperId,int cursorId,int maxPages,int dispatchedCount,
                       boolean autoApply,String reasonCode,boolean discoveryDone,int processedCount,int successCount,int failedCount,int autoAppliedCount,int reviewRequiredCount) {
        static View from(Batch b) {return new View(b.getId(),b.getStatus(),b.getAfterId(),b.getUpperId(),b.getCursorId(),b.getMaxPages(),b.getDispatchedCount(),b.isAutoApply(),b.getReasonCode(),b.isDiscoveryDone(),b.getProcessedCount(),b.getSuccessCount(),b.getFailedCount(),b.getAutoAppliedCount(),b.getReviewRequiredCount());}
    }
    private final OcrBatchMapper mapper;private final OcrMapper queue;private final MedicalAccess access;
    private final OcrJobService jobs;private final OcrLoadGuard guard;private final TransactionTemplate transactions;
    private final OcrQualityGate quality;
    public OcrBatchService(OcrBatchMapper mapper,OcrMapper queue,MedicalAccess access,OcrJobService jobs,OcrLoadGuard guard,TransactionTemplate transactions,OcrQualityGate quality) {
        this.mapper=mapper;this.queue=queue;this.access=access;this.jobs=jobs;this.guard=guard;this.transactions=transactions;
        this.quality=quality;
    }
    public Preview preview(AuthSession session,Request request) {
        authorize(session);validate(request);
        int upper=request.upperId()==0?mapper.maximumScanId():request.upperId();
        if(upper<request.afterId()) throw new BusinessException(400,"扫描上界小于起点");
        var rows=mapper.candidates(request.afterId(),upper,request.maxPages()+1);
        List<Integer> types=List.of();
        try {var config=jobs.configuration();types=quality.types(Objects.requireNonNullElse(queue.ruleVersion(),"none"),config.fingerprint());}
        catch(RuntimeException unavailable) { /* Preview remains read-only when OCR is off. */ }
        return new Preview(Math.min(rows.size(),request.maxPages()),upper,rows.size()>request.maxPages(),guard.reason(),!types.isEmpty(),quality.checksum(),types);
    }
    public View create(AuthSession session,Request request) {
        AuthSession initial=authorize(session);validate(request);
        var config=jobs.configuration();
        String ruleVersion=Objects.requireNonNullElse(queue.ruleVersion(),"none");
        if(request.autoApply()) {
            access.require(initial.getId(),"classification:auto-apply","classification:review");
            if(!Objects.equals(request.policyChecksum(),quality.checksum())||quality.types(ruleVersion,config.fingerprint()).isEmpty())
                throw new BusinessException(409,"验收策略已变化或缺少独立证据，请重新预览");
        }
        return transactions.execute(tx->{
            AuthSession actor=request.autoApply()
                    ? access.requireWrite(initial.getId(),"record:read","ocr:run","ocr:batch-run","classification:auto-apply","classification:review")
                    : authorizeWrite(initial);
            if(!queue.creationLock()) throw new BusinessException(429,"OCR 队列繁忙");
            if(!queue.ruleSnapshotLock()) throw new BusinessException(409,"规则正在发布，请稍后重试");
            if(!Objects.equals(ruleVersion,Objects.requireNonNullElse(queue.ruleVersion(),"none"))) throw new BusinessException(409,"规则已变化，请重新预览");
            Batch existing=mapper.idempotent(actor.getId(),request.idempotencyKey());
            if(existing!=null) {
                if(existing.getAfterId()!=request.afterId() || (request.upperId()!=0 && existing.getUpperId()!=request.upperId())
                        || existing.getMaxPages()!=request.maxPages() || existing.isAutoApply()!=request.autoApply())
                    throw new BusinessException(409,"幂等键已用于其他批次范围");
                if(request.autoApply() && !Objects.equals(existing.getPolicyChecksum(),request.policyChecksum()))
                    throw new BusinessException(409,"幂等键已绑定其他验收策略，请先核对原批次");
                return View.from(existing);
            }
            if(mapper.activeCount()>=10) throw new BusinessException(429,"历史活动批次已达到上限 10");
            Batch batch=new Batch();batch.setId(UUID.randomUUID().toString());batch.setOwnerUserId(actor.getId());batch.setCreatedBy(actor.getUsername());
            batch.setIdempotencyKey(request.idempotencyKey());batch.setAfterId(request.afterId());
            batch.setUpperId(request.upperId()==0?mapper.maximumScanId():request.upperId());batch.setCursorId(request.afterId());
            if(batch.getUpperId()<request.afterId()) throw new BusinessException(400,"扫描上界小于起点");
            batch.setMaxPages(request.maxPages());batch.setStatus("RUNNING");batch.setAutoApply(request.autoApply());
            batch.setPolicyChecksum(request.autoApply()?quality.checksum():null);
            batch.setConfigSnapshot(json(config));batch.setRuleSetVersion(ruleVersion);
            batch.setLexiconVersion(Objects.requireNonNullElse(queue.lexiconVersion(),"none"));
            if(mapper.insert(batch)!=1) throw new DataIntegrityViolationException("OCR batch registration not confirmed");
            return View.from(batch);
        });
    }
    public Batch owned(AuthSession session,String id) {
        return requireOwner(authorize(session),mapper.batch(id));
    }
    private AuthSession authorizeWrite(AuthSession session) {
        return access.requireWrite(session==null?null:session.getId(),"record:read","ocr:run","ocr:batch-run");
    }
    private Batch requireOwner(AuthSession actor,Batch batch) {
        if(batch==null) throw new BusinessException(404,"历史批次不存在");
        if(!actor.isAdmin()&&!actor.getId().equals(batch.getOwnerUserId())) throw new BusinessException(403,"无权访问此批次");
        return batch;
    }
    public View get(AuthSession session,String id) {return View.from(owned(session,id));}
    public List<View> list(AuthSession session,String after) {
        AuthSession actor=authorize(session);return mapper.list(actor.getId(),actor.isAdmin(),after).stream().map(View::from).toList();
    }
    public List<String> children(AuthSession session,String id,String after) {owned(session,id);return mapper.jobs(id,after);}
    public View action(AuthSession session,String id,String action) {
        transactions.executeWithoutResult(tx->{
            AuthSession actor=authorizeWrite(session);
            Batch batch=requireOwner(actor,mapper.lock(id));
            if("cancel".equals(action)) {
                if(!Set.of("RUNNING","PAUSED","CANCEL_REQUESTED").contains(batch.getStatus())) return;
                updateStatus(id,"CANCEL_REQUESTED",null);cancelChildren(id);
            } else if("pause".equals(action)&&"RUNNING".equals(batch.getStatus())) updateStatus(id,"PAUSED","USER_PAUSED");
            else if("resume".equals(action)&&"PAUSED".equals(batch.getStatus())) updateStatus(id,"RUNNING",null);
            else throw new BusinessException(409,"批次状态不支持此操作");
        });return get(session,id);
    }
    @Scheduled(fixedDelayString="${ocr.runtime.batch-poll-millis:3000}") public void dispatch() {
        if(!jobs.enabled()) return;
        int registrationFailures = 0;
        for(String id:mapper.runnable()) {
            try {transactions.executeWithoutResult(tx->advance(id));}
            catch(BusinessException e) {mapper.pauseRunningOnDispatchFailure(id);}
            catch(org.springframework.dao.DuplicateKeyException e) { /* Same archive raced a manual request; cursor transaction rolls back. */ }
            catch (DataIntegrityViolationException failure) {
                // 登记事务已回滚。只暂停仍在运行的批次，保留已提交的取消和游标。
                mapper.pauseRunningOnRegistrationFailure(id);
                registrationFailures++;
            }
        }
        if (registrationFailures > 0) {
            // 保留调度失败信号，避免数据库异常详情携带影像和任务信息。
            throw new DataIntegrityViolationException("OCR batch registration failures: " + registrationFailures);
        }
    }
    private void cancelChildren(String id) {
        mapper.cancelJobs(id);
        // 已完成的子任务无需取消，不能用登记总数判断取消是否完整。
        if(mapper.hasUncancelledJobs(id)) throw new BusinessException(409,"子任务取消未保存，请刷新核对");
    }

    private void updateStatus(String id,String status,String reason) {
        if(mapper.status(id,status,reason)!=1) throw new BusinessException(409,"批次状态未保存，请刷新核对");
    }

    private void advanceCursor(String id,int cursor,int count,boolean done) {
        if(mapper.advance(id,cursor,count,done)!=1)
            throw new DataIntegrityViolationException("OCR batch checkpoint not confirmed");
    }

    private void advance(String id) {
        if(!queue.creationLock()) return;
        Batch batch=mapper.lock(id);
        if(batch==null||!Set.of("RUNNING","CANCEL_REQUESTED").contains(batch.getStatus())) return;
        int pending=mapper.pending(id);
        // 最后一个子任务可能刚刚结束，确认无在途任务后再汇总最终计数。
        if(mapper.progress(id)!=1) throw new BusinessException(409,"批次进度未保存");
        if("CANCEL_REQUESTED".equals(batch.getStatus())) {
            cancelChildren(id);if(pending==0) updateStatus(id,"CANCELLED",null);return;
        }
        access.require(batch.getOwnerUserId(),"record:read","ocr:run","ocr:batch-run");
        if(pending>0) return;
        if(batch.isDiscoveryDone()) {
            if(mapper.pendingAutomatic(id)>0) {mapper.reason(id,quality.enabled()?"WAITING_AUTO_APPLY":"AUTO_APPLY_DISABLED");return;}
            updateStatus(id,mapper.outcome(id,batch.getDispatchedCount()),null);return;
        }
        if(!guard.allowed()) {mapper.reason(id,guard.reason());return;}
        int available=100-queue.queued();if(available<=0) {mapper.reason(id,"QUEUE_FULL");return;}
        int remaining=batch.getMaxPages()-batch.getDispatchedCount();
        if(remaining<=0) {advanceCursor(id,batch.getCursorId(),0,true);return;}
        List<Candidate> candidates=mapper.candidates(batch.getCursorId(),batch.getUpperId(),Math.min(200,remaining));
        Map<Long,List<Integer>> grouped=new LinkedHashMap<>();int cursor=batch.getCursorId();int selected=0;
        for(Candidate candidate:candidates) {
            if(!grouped.containsKey(candidate.archiveId())) {
                if(grouped.size()>=available||mapper.busyArchive(candidate.archiveId())) break;
                grouped.put(candidate.archiveId(),new ArrayList<>());
            }
            grouped.get(candidate.archiveId()).add(candidate.id());cursor=candidate.id();selected++;
        }
        for(var entry:grouped.entrySet()) {
            Job job=new Job();job.setId(UUID.randomUUID().toString());job.setArchiveId(entry.getKey());job.setBatchId(id);
            job.setOwnerUserId(batch.getOwnerUserId());job.setCreatedBy(batch.getCreatedBy());job.setConfigSnapshot(batch.getConfigSnapshot());
            job.setRuleSetVersion(batch.getRuleSetVersion());job.setLexiconVersion(batch.getLexiconVersion());
            OcrJobService.register(queue,job,entry.getValue());
        }
        boolean done=candidates.isEmpty()||batch.getDispatchedCount()+selected>=batch.getMaxPages()||cursor>=batch.getUpperId();
        advanceCursor(id,cursor,selected,done);
    }
    private AuthSession authorize(AuthSession session) {return access.require(session==null?null:session.getId(),"record:read","ocr:run","ocr:batch-run");}
    private void validate(Request r) {
        if(r==null||r.afterId()<0||r.upperId()<0||(r.upperId()!=0&&r.upperId()<r.afterId())||r.maxPages()<1||r.maxPages()>10000
                ||r.idempotencyKey()==null||!r.idempotencyKey().matches("[A-Za-z0-9._:-]{1,128}")) throw new BusinessException(400,"历史批次范围无效");
    }
    private String json(Object value) {try{return OcrProtocol.JSON.writeValueAsString(value);}catch(Exception e){throw new BusinessException(400,"OCR 配置无效");}}
}
