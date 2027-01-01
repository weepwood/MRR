package com.weepwood.imgapi.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.domain.MedicalRecordType;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.mapper.ClassificationMapper.*;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.ocr.OcrInput;
import com.weepwood.imgapi.utils.AuthContext;
import org.slf4j.MDC;
import org.springframework.cache.CacheManager;
import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;
import java.util.Objects;

/** Sole application path for formal image-type mutation, with short atomic audit transactions. */
@Service
public class ImageTypeService {
    private final ClassificationMapper mapper; private final OcrMapper ocr; private final MedicalAccess access;
    private final OcrInput input; private final TransactionTemplate transactions; private final CacheManager caches;
    public ImageTypeService(ClassificationMapper mapper,OcrMapper ocr,MedicalAccess access,OcrInput input,
                            TransactionTemplate transactions,CacheManager caches) {
        this.mapper=mapper;this.ocr=ocr;this.access=access;this.input=input;this.transactions=transactions;this.caches=caches;
    }
    public int manual(Integer scanId,Integer type) {
        if(!MedicalRecordType.isSupported(type)) throw new BusinessException(400,"病案类型无效");
        AuthSession session=AuthContext.getCurrentUser();
        AuthSession actor=access.require(session==null?null:session.getId(),"record:edit");
        return transactions.execute(tx->{
            AuthSession currentActor=access.requireWrite(actor.getId(),"record:edit");
            TypeState scan=mapper.lockScan(scanId); requireActive(scan);
            apply(scan,type,"MANUAL_EDIT",null,currentActor); return 1;
        });
    }
    public void review(AuthSession session,Long suggestionId,String action,Integer requestedType) {
        AuthSession actor=access.require(session==null?null:session.getId(),"record:read","classification:review");
        if(action==null || !java.util.Set.of("ACCEPT","REJECT","OVERRIDE").contains(action)) throw new BusinessException(400,"审核动作无效");
        // Read metadata first; IO never runs while holding database row locks.
        Suggestion snapshot=transactions.execute(tx->mapper.lockSuggestion(suggestionId));
        if(snapshot==null) throw new BusinessException(404,"分类建议不存在");
        if("REJECT".equals(action)) {
            transactions.executeWithoutResult(tx->{
                AuthSession currentActor=access.requireWrite(actor.getId(),"record:read","classification:review");
                Suggestion current=mapper.lockSuggestion(suggestionId); requirePending(current);
                if(mapper.reviewed(suggestionId,"REJECTED",null,currentActor.getUsername())!=1)
                    throw new BusinessException(409,"建议已被处理");
            }); return;
        }
        AuthSession authorized="OVERRIDE".equals(action)?access.require(actor.getId(),"classification:override"):actor;
        int type="OVERRIDE".equals(action)?Objects.requireNonNullElse(requestedType,-1):snapshot.getSuggestedType();
        if(!MedicalRecordType.isSupported(type)) throw new BusinessException(400,"病案类型无效");
        final AuthSession reviewer=authorized;
        try(var source=input.prepare(snapshot.getScanId(),()->false)) {
            transactions.executeWithoutResult(tx->{
                AuthSession currentActor=access.requireWrite(reviewer.getId(),"OVERRIDE".equals(action)
                        ? new String[]{"record:read","classification:review","classification:override"}
                        : new String[]{"record:read","classification:review"});
                Suggestion current=mapper.lockSuggestion(suggestionId); requirePending(current);
                TypeState scan=mapper.lockScan(current.getScanId()); requireActive(scan);
                // Same lock order as automatic application: suggestion -> scan -> OCR fact.
                // Keep the verified OCR version stable through the type + audit commit.
                var fact=ocr.lockFact(current.getScanId());
                var job = ocr.job(current.getJobId());
                if (job == null || fact == null || !Objects.equals(current.getScanId(), snapshot.getScanId())
                        || !Objects.equals(job.getArchiveId(), scan.getArchiveId())
                        || !fact.matchesSource(job.getArchiveId(), current.getOcrResultVersion(), current.getOcrContentHash())
                        || !source.hash().equals(current.getOcrContentHash()) || !ocr.belongs(scan.getId(),scan.getArchiveId())
                        || scan.getTypeVersion()!=current.getOriginalTypeVersion() || !Objects.equals(scan.getBtype(),current.getOriginalType()))
                    throw new BusinessException(409,"影像或类型已变化，请重新生成建议");
                apply(scan,type,"OVERRIDE".equals(action)?"OVERRIDE_SUGGESTION":"ACCEPT_SUGGESTION",current,currentActor);
                if(mapper.reviewed(current.getId(),"OVERRIDE".equals(action)?"OVERRIDDEN":"ACCEPTED",type,currentActor.getUsername())!=1)
                    throw new BusinessException(409,"建议已被处理");
            });
        }
    }
    public void apply(TypeState scan,int type,String operation,Suggestion suggestion,AuthSession actor) {
        apply(scan,type,operation,suggestion,actor,"HUMAN",null,null,null);
    }
    public void apply(TypeState scan,int type,String operation,Suggestion suggestion,AuthSession actor,String mode,String batch,String policy,Long reverts) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("类型变更需要事务");
        if(mapper.change(scan.getId(),type,scan.getTypeVersion())!=1) throw new BusinessException(409,"影像类型已变化");
        if(mapper.audit(scan,type,operation,suggestion,actor,MDC.get("requestId"),scan.getTypeVersion()+1,mode,batch,policy,reverts)!=1) {
            throw new BusinessException(409,"影像类型审计写入未确认");
        }
        ScanQueryCacheInvalidation.afterCommit(caches);
    }
    private void requireActive(TypeState scan) {
        if(scan==null || scan.getUploadflag()==null || scan.getUploadflag()==0) throw new BusinessException(404,"影像不存在或已删除");
    }
    private void requirePending(Suggestion suggestion) {
        if(suggestion==null || !"PENDING".equals(suggestion.getReviewStatus())) throw new BusinessException(409,"建议已被处理");
    }
}
