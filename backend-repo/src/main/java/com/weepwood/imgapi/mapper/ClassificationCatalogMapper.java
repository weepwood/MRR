package com.weepwood.imgapi.mapper;

import com.weepwood.imgapi.ocr.ClassificationEngine.*;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface ClassificationCatalogMapper {
    record Version(String version,String name,String status) {}
    @Select("SELECT version,name,status FROM app.mr_classification_rule_set ORDER BY created_at DESC,id DESC LIMIT 50") List<Version> versions();
    record Draft(long ruleId, long lexiconId) {}

    @Select("""
        SELECT r.id AS rule_id, l.id AS lexicon_id
        FROM app.mr_classification_rule_set r JOIN app.mr_ocr_lexicon_set l USING (version)
        WHERE r.version=#{version} AND r.status='DRAFT' AND l.status='DRAFT'
        FOR UPDATE OF r,l
        """)
    Draft lockDraft(String version);

    // 编辑与发布先锁住同一对父记录。读取期间保持共享锁，避免拼出跨版本的规则和词库。
    @Select("SELECT version,name,status FROM app.mr_classification_rule_set WHERE version=#{version} FOR SHARE")
    Version version(String version);
    @Select("SELECT status FROM app.mr_ocr_lexicon_set WHERE version=#{version} FOR SHARE")
    String lexiconStatus(String version);
    @Update("UPDATE app.mr_classification_rule_set SET name=#{name},updated_at=NOW() WHERE version=#{version} AND status='DRAFT'")
    int rename(@Param("version") String version,@Param("name") String name);
    @Update("UPDATE app.mr_ocr_lexicon_set SET name=#{name},updated_at=NOW() WHERE version=#{version} AND status='DRAFT'")
    int renameLexicon(@Param("version") String version,@Param("name") String name);
    @Select(value="INSERT INTO app.mr_classification_rule_set(name,version,created_by,created_by_id) VALUES(#{name},#{version},#{actor},#{actorId}) RETURNING id",affectData=true)
    Long createRules(@Param("name") String name,@Param("version") String version,@Param("actor") String actor,@Param("actorId") Long actorId);
    @Select(value="INSERT INTO app.mr_ocr_lexicon_set(name,version,created_by,created_by_id) VALUES(#{name},#{version},#{actor},#{actorId}) RETURNING id",affectData=true)
    Long createLexicon(@Param("name") String name,@Param("version") String version,@Param("actor") String actor,@Param("actorId") Long actorId);
    @Insert("""
        INSERT INTO app.mr_classification_rule_entry(rule_set_id,target_type,keyword,match_scope,match_mode,weight,negative,required,priority,enabled)
        VALUES(#{set},#{r.targetType},#{r.keyword},#{r.matchScope},#{r.matchMode},#{r.weight},#{r.negative},#{r.required},#{r.priority},#{r.enabled})
        """) int rule(@Param("set") Long set,@Param("r") Rule rule);
    // 编辑器只展示启用词条的三个文本字段。同名修改保留备注、类别和原记录 ID。
    @Insert("""
        INSERT INTO app.mr_ocr_lexicon_entry AS e (lexicon_set_id,term,aliases,common_ocr_errors)
        VALUES(#{set},#{term},CAST(#{aliases} AS jsonb),CAST(#{errors} AS jsonb))
        ON CONFLICT (lexicon_set_id,term) DO UPDATE SET
            aliases=EXCLUDED.aliases, common_ocr_errors=EXCLUDED.common_ocr_errors, updated_at=NOW()
        WHERE e.enabled
        """)
    int lexicon(@Param("set") Long set,@Param("term") String term,@Param("aliases") String aliases,@Param("errors") String errors);

    @Delete("DELETE FROM app.mr_classification_rule_entry WHERE rule_set_id=#{id} " +
            "AND EXISTS(SELECT 1 FROM app.mr_classification_rule_set WHERE id=#{id} AND status='DRAFT')")
    void clearRules(long id);

    @Delete("""
        <script>
        DELETE FROM app.mr_ocr_lexicon_entry WHERE lexicon_set_id=#{id} AND enabled
        AND EXISTS(SELECT 1 FROM app.mr_ocr_lexicon_set WHERE id=#{id} AND status='DRAFT')
        <if test="!entries.isEmpty()">
          AND term NOT IN <foreach collection="entries" item="item" open="(" separator="," close=")">#{item.term}</foreach>
        </if>
        </script>
        """)
    void clearRemovedTerms(@Param("id") long id, @Param("entries") List<Lexicon> entries);

    @Select("""
        SELECT (SELECT count(*) FROM app.mr_classification_rule_entry WHERE rule_set_id=#{ruleId})=#{rules}
           AND (SELECT count(*) FROM app.mr_ocr_lexicon_entry WHERE lexicon_set_id=#{lexiconId} AND enabled)=#{terms}
        """)
    boolean matchesCounts(@Param("ruleId") long ruleId, @Param("lexiconId") long lexiconId,
                          @Param("rules") int rules, @Param("terms") int terms);

    @Select("SELECT pg_try_advisory_xact_lock(1804519)") boolean publicationLock();
    @Update("UPDATE app.mr_classification_rule_set SET status='ARCHIVED',updated_at=NOW() WHERE status='PUBLISHED'") void archiveRules();
    @Update("UPDATE app.mr_ocr_lexicon_set SET status='ARCHIVED',updated_at=NOW() WHERE status='PUBLISHED'") void archiveLexicon();
    @Update("UPDATE app.mr_classification_rule_set SET status='PUBLISHED',published_by=#{actor},published_at=NOW(),updated_at=NOW() WHERE version=#{version} AND status='DRAFT'")
    int publishRules(@Param("version") String version,@Param("actor") String actor);
    @Update("UPDATE app.mr_ocr_lexicon_set SET status='PUBLISHED',published_by=#{actor},published_at=NOW(),updated_at=NOW() WHERE version=#{version} AND status='DRAFT'")
    int publishLexicon(@Param("version") String version,@Param("actor") String actor);
}
