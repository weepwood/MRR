package com.weepwood.imgapi.service;

import com.weepwood.imgapi.security.MedicalAccess;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.*;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.ocr.ClassificationEngine.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

@Service
public class ClassificationCatalogService {
    public record Bundle(String name,List<Rule> rules,List<Lexicon> lexicon) {}
    public record VersionView(String version, String name, String status) {}
    private final OcrMapper ocr;
    private final ClassificationCatalogMapper catalog; private final ClassificationMapper mapper;
    private final MedicalAccess access; private final TransactionTemplate transactions;
    private final ClassificationEngine engine=new ClassificationEngine();
    public ClassificationCatalogService(ClassificationCatalogMapper catalog,ClassificationMapper mapper,OcrMapper ocr,MedicalAccess access,TransactionTemplate transactions) {
        this.ocr=ocr;this.catalog=catalog;this.mapper=mapper;this.access=access;this.transactions=transactions;
    }
    public String create(AuthSession session,Bundle bundle) {
        AuthSession actor=authorize(session); validate(bundle);
        return transactions.execute(tx->{
            String version=UUID.randomUUID().toString();
            Long rules=catalog.createRules(bundle.name(),version,actor.getUsername(),actor.getId());
            Long lexicon=catalog.createLexicon(bundle.name(),version,actor.getUsername(),actor.getId());
            if (rules == null || lexicon == null) throw incompleteDraft();
            save(rules, lexicon, bundle);
            return version;
        });
    }
    public void update(AuthSession session,String version,Bundle bundle) {
        authorize(session); validate(bundle);
        transactions.executeWithoutResult(tx->{
            var draft = catalog.lockDraft(version);
            if (draft == null) throw new BusinessException(409, "仅可修改同一版本的规则和词库草稿");
            if (catalog.rename(version, bundle.name()) != 1 || catalog.renameLexicon(version, bundle.name()) != 1) {
                throw incompleteDraft();
            }
            catalog.clearRules(draft.ruleId());
            catalog.clearRemovedTerms(draft.lexiconId(), bundle.lexicon());
            save(draft.ruleId(), draft.lexiconId(), bundle);
        });
    }
    public List<VersionView> versions(AuthSession session) {
        authorize(session);
        return catalog.versions().stream().map(v -> new VersionView(v.version(), v.name(), v.status())).toList();
    }
    public Bundle get(AuthSession session,String version) {
        authorize(session);
        return transactions.execute(tx -> readBundle(version));
    }
    private Bundle readBundle(String version) {
        var current = catalog.version(version);
        if (current == null) throw new BusinessException(404, "规则版本不存在");
        if (!current.status().equals(catalog.lexiconStatus(version))) {
            throw new BusinessException(409, "规则与词库版本不一致");
        }
        var rules=mapper.rules(version);var rows=mapper.lexicon(version);List<Lexicon> lexicon=new ArrayList<>();
        try {
            for(var row:rows) lexicon.add(new Lexicon(row.getTerm(),OcrProtocol.JSON.readValue(row.getAliases(),new TypeReference<>(){}),
                    OcrProtocol.JSON.readValue(row.getCommonOcrErrors(),new TypeReference<>(){})));
            return new Bundle(current.name(),rules,lexicon);
        } catch(Exception e) {throw new BusinessException(409,"词库格式无效");}
    }
    public void publish(AuthSession session,String version) {
        AuthSession actor=authorize(session);
        transactions.executeWithoutResult(tx->{
            if(!catalog.publicationLock()) throw new BusinessException(409,"有其他规则正在发布");
            if (catalog.lockDraft(version) == null) throw new BusinessException(409, "仅可发布同一版本的规则和词库草稿");
            Bundle bundle=get(session,version);validate(bundle);
            if(bundle.rules().isEmpty()) throw new BusinessException(400,"不能发布空规则");
            catalog.archiveRules();catalog.archiveLexicon();
            if(catalog.publishRules(version,actor.getUsername())!=1 || catalog.publishLexicon(version,actor.getUsername())!=1)
                throw new BusinessException(409,"规则与词库版本不一致");
        });
    }
    public Outcome test(AuthSession session,String version,Integer scan) {
        AuthSession actor=authorize(session);access.require(actor.getId(),"record:read","ocr:text-read");
        var fact=ocr.fact(scan);
        if(fact==null || !ocr.belongs(scan,fact.getArchiveId())) throw new BusinessException(404,"没有有效 OCR 结果");
        // 版本不存在或两侧不一致时保留读取草稿的业务状态。
        Bundle bundle = get(session, version);
        try {
            var page=new OcrProtocol.Result("test",fact.getImageWidth(),fact.getImageHeight(),
                    OcrProtocol.JSON.readValue(fact.getLinesJson(),new TypeReference<>(){}),fact.getEngineVersion());
            return engine.classify(bundle.rules(),bundle.lexicon(),page);
        } catch(Exception e) {throw new BusinessException(400,"规则测试失败");}
    }
    private AuthSession authorize(AuthSession session) {return access.require(session==null?null:session.getId(),"ocr:config");}
    private void validate(Bundle bundle) {
        if(bundle==null || bundle.name()==null || bundle.name().isBlank() || bundle.name().length()>128 || bundle.rules()==null
                || bundle.rules().size()>1000 || bundle.lexicon()==null || bundle.lexicon().size()>1000) throw new BusinessException(400,"规则集参数无效");
        try {
            requireStorableText(bundle.name());
            // 与两张条目表的唯一键一致，在改动草稿前报告重复输入。
            record RuleKey(int type, String keyword, String scope, String mode, boolean negative) {}
            Set<RuleKey> keys = new HashSet<>();
            for (Rule rule : bundle.rules()) {
                engine.validate(rule);
                requireStorableText(rule.keyword());
                // 规则表 NUMERIC(8,3)，与配置页最小权重对齐，避免正权重落库变成零。
                if (rule.weight() < 0.001) throw new IllegalArgumentException();
                if (!keys.add(new RuleKey(rule.targetType(), rule.keyword(), rule.matchScope(), rule.matchMode(), rule.negative()))) {
                    throw new IllegalArgumentException();
                }
            }
            Set<String> terms = new HashSet<>();
            for(Lexicon entry:bundle.lexicon()) {
                if (!terms.add(entry.term())) throw new IllegalArgumentException();
                if(entry.term()==null || entry.term().isBlank() || entry.term().length()>256 || entry.aliases()==null || entry.commonOcrErrors()==null
                        || entry.aliases().size()>30 || entry.commonOcrErrors().size()>30) throw new IllegalArgumentException();
                requireStorableText(entry.term());
                for (String value : java.util.stream.Stream.concat(entry.aliases().stream(), entry.commonOcrErrors().stream()).toList()) {
                    if (value == null || value.isBlank() || value.length() > 256) throw new IllegalArgumentException();
                    requireStorableText(value);
                }
            }
        } catch(Exception e) {throw new BusinessException(400,"分类规则或词库无效");}
    }

    // PostgreSQL 文本和 JSONB 不可存储 NUL，未配对的代理字符在编码时也无法原样保留。
    private static void requireStorableText(String value) {
        if (value.codePoints().anyMatch(code -> code == 0 || Character.getType(code) == Character.SURROGATE)) {
            throw new IllegalArgumentException();
        }
    }

    private void save(long ruleSet, long lexiconSet, Bundle bundle) {
        try {
            for (var rule : bundle.rules()) {
                if (catalog.rule(ruleSet, rule) != 1) throw incompleteDraft();
            }
            for (var entry : bundle.lexicon()) {
                if (catalog.lexicon(lexiconSet, entry.term(), OcrProtocol.JSON.writeValueAsString(entry.aliases()),
                        OcrProtocol.JSON.writeValueAsString(entry.commonOcrErrors())) != 1) throw incompleteDraft();
            }
        } catch (JsonProcessingException invalid) {
            throw new BusinessException(400, "词库格式无效");
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            throw incompleteDraft();
        }
        if (!catalog.matchesCounts(ruleSet, lexiconSet, bundle.rules().size(), bundle.lexicon().size())) {
            throw incompleteDraft();
        }
    }

    private static BusinessException incompleteDraft() {
        return new BusinessException(409, "规则与词库草稿未完整保存，操作已回滚");
    }
}
