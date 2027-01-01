package com.weepwood.imgapi.service;

import com.weepwood.imgapi.service.OcrWrite.MissedWrite;
import static com.weepwood.imgapi.service.OcrWrite.requireWrite;

import com.fasterxml.jackson.core.type.TypeReference;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.ocr.OcrModels.*;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class ClassificationService {
    public record SuggestionView(Long id, Integer scanId, String jobId, Integer originalType,
                                 long originalTypeVersion, Integer suggestedType, Double ruleScore,
                                 Double ocrConfidence, String reviewStatus, String ocrContentHash,
                                 String ocrResultVersion, String ruleSetVersion, String lexiconVersion,
                                 boolean autoEligible, String reasonCode, String matchedRules,
                                 String excludedRules, String autoStatus) {
        static SuggestionView from(ClassificationMapper.Suggestion row) {
            return new SuggestionView(row.getId(), row.getScanId(), row.getJobId(), row.getOriginalType(),
                    row.getOriginalTypeVersion(), row.getSuggestedType(), row.getRuleScore(),
                    row.getOcrConfidence(), row.getReviewStatus(), row.getOcrContentHash(),
                    row.getOcrResultVersion(), row.getRuleSetVersion(), row.getLexiconVersion(),
                    row.isAutoEligible(), row.getReasonCode(), row.getMatchedRules(),
                    row.getExcludedRules(), row.getAutoStatus());
        }
    }

    List<SuggestionView> suggestions(String jobId, long after) {
        return mapper.suggestions(jobId, Math.max(0, after)).stream().map(SuggestionView::from).toList();
    }

    private final ClassificationMapper mapper;
    private final OcrMapper ocr;
    private final ClassificationEngine engine=new ClassificationEngine();
    public ClassificationService(ClassificationMapper mapper,OcrMapper ocr) { this.mapper=mapper;this.ocr=ocr; }
    public void classify(Job job, Item item, Fact fact, boolean confident) {
        try {
            var rules=mapper.rules(job.getRuleSetVersion());
            var rows=mapper.lexicon(job.getLexiconVersion());
            if(rules.size()>1000 || rows.size()>1000) throw new OcrFailure("RULE_LIMIT");
            List<ClassificationEngine.Lexicon> lexicon=new java.util.ArrayList<>();
            for(var row:rows) lexicon.add(new ClassificationEngine.Lexicon(row.getTerm(),strings(row.getAliases()),strings(row.getCommonOcrErrors())));
            List<OcrProtocol.Line> lines=OcrProtocol.JSON.readValue(fact.getLinesJson(),new TypeReference<>(){});
            var page=new OcrProtocol.Result("classification",fact.getImageWidth(),fact.getImageHeight(),lines,fact.getEngineVersion());
            var outcome=engine.classify(rules,lexicon,page);
            mapper.supersede(item.getScanId(),fact.getResultVersion());
            if(outcome.targetType()==null) return;
            var scan=mapper.scan(item.getScanId());
            var suggestion=new ClassificationMapper.Suggestion();
            suggestion.setScanId(item.getScanId());suggestion.setJobId(job.getId());suggestion.setOriginalType(item.getOriginalType());
            suggestion.setOriginalTypeVersion(item.getOriginalTypeVersion());suggestion.setSuggestedType(outcome.targetType());
            suggestion.setRuleScore(outcome.score());suggestion.setOcrConfidence(fact.getConfidence());
            suggestion.setMatchedRules(OcrProtocol.JSON.writeValueAsString(outcome.matched()));suggestion.setExcludedRules(OcrProtocol.JSON.writeValueAsString(outcome.excluded()));
            suggestion.setOcrContentHash(fact.getContentHash());suggestion.setOcrResultVersion(fact.getResultVersion());
            suggestion.setRuleSetVersion(job.getRuleSetVersion());suggestion.setLexiconVersion(job.getLexiconVersion());
            suggestion.setAutoEligible(confident && outcome.autoEligible() && scan != null
                    && scan.getTypeVersion() == item.getOriginalTypeVersion());
            suggestion.setReasonCode(!confident && outcome.autoEligible() ? "LOW_CONFIDENCE" : outcome.reason());
            requireWrite(mapper.suggest(suggestion));
            requireWrite(mapper.classified(job.getId(),item.getScanId(),outcome.targetType(),outcome.score(),fact.getConfidence(),
                    confident ? "SUGGESTED" : "LOW_CONFIDENCE"));
        } catch(OcrFailure | MissedWrite | org.springframework.dao.DataAccessException e) {throw e;} catch(Exception e) {throw new OcrFailure("CLASSIFICATION_FAILED");}
    }
    private List<String> strings(String json) throws java.io.IOException {return OcrProtocol.JSON.readValue(json,new TypeReference<>(){});}
}
