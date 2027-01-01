package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionStatus;

/** Test-only staging observer. No Bean, writer, production migration or execution authority. */
final class ArchiveWriteShadowProbe {
    static final int LIMIT = 100;
    enum Family {
        SCAN("mrr_scan_import_stage", "mr_scan", "t.folder=s.folder AND t.filename=s.filename", "ROW(t.brxh,t.btype,t.file_size) IS NOT DISTINCT FROM ROW(s.brxh,s.btype,s.file_size)"),
        BOX("mrr_archive_box_import_stage", "mr_archive_box_record", "t.sjh IS NOT DISTINCT FROM s.sjh AND t.bah IS NOT DISTINCT FROM s.bah", "ROW(t.box_no,t.expected_box_no,t.status,t.remark) IS NOT DISTINCT FROM ROW(s.box_no,s.expected_box_no,s.status,s.remark)");
        final String stage, table, join, payload;
        Family(String stage,String table,String join,String payload){this.stage=stage;this.table=table;this.join=join;this.payload=payload;}
    }
    static final class BudgetExceeded extends IllegalStateException {
        BudgetExceeded(){super("shadow budget exceeded");}
    }
    enum Outcome { COMPLETE, BUDGET_EXCEEDED, QUERY_OR_REGISTRATION_FAILED }
    record Attempt<T>(Outcome outcome,T value) {}
    /** Only for isolated observation operations, never wrap an old writer. */
    static <T> Attempt<T> isolated(TransactionStatus tx,Supplier<T> observation){
        Object save=tx.createSavepoint();
        try{
            T result=observation.get();
            tx.releaseSavepoint(save);
            return new Attempt<>(Outcome.COMPLETE,result);
        }catch(BudgetExceeded | DataAccessException failure){
            tx.rollbackToSavepoint(save);
            tx.releaseSavepoint(save);
            return new Attempt<>(failure instanceof BudgetExceeded?Outcome.BUDGET_EXCEEDED:Outcome.QUERY_OR_REGISTRATION_FAILED,null);
        }
    }
    enum Reason { MATCH_REVIEW_ONLY, TARGET_DIVERGED, CREATION_REVIEW_REQUIRED, IDENTITY_REVIEW_REQUIRED, SOURCE_MISMATCH }
    record Plan(int row, String state, Long expected) {
        @Override public String toString(){return "Plan[row="+row+",state="+state+"]";}
    }
    record Comparison(int row, Reason reason) {}
    private final JdbcTemplate db;
    private final ArchiveIdentityObservationRepository observations;
    private final boolean enabled;
    ArchiveWriteShadowProbe(JdbcTemplate db){this(db,false);}
    ArchiveWriteShadowProbe(JdbcTemplate db,boolean enabled){
        this.db=db;this.enabled=enabled;this.observations=new ArchiveIdentityObservationRepository(db);
    }
    List<Plan> plan(Family family){
        if(!enabled)return List.of();
        var rows=db.queryForList("SELECT source_row,bah,sjh FROM pg_temp."+family.stage+" ORDER BY seq LIMIT "+(LIMIT+1));
        if(rows.size()>LIMIT)throw new BudgetExceeded();
        List<Plan> plans=new ArrayList<>();
        for(var row:rows){
            var observed=observations.observe((String)row.get("bah"),(String)row.get("sjh"));
            String state=observed.resolutionState();
            if(!"COMPLETE".equals(observed.identityState()))state="INCOMPLETE";
            Long target="UNIQUE_MATCH".equals(state)?Long.valueOf(observed.observedArchiveId()):null;
            plans.add(new Plan((Integer)row.get("source_row"),state,target));
        }
        return List.copyOf(plans);
    }
    List<Comparison> compare(Family family,List<Plan> plans){
        if(!enabled)return List.of();
        var actual=db.queryForList("SELECT s.source_row,t.id,t.archive_id,s.archive_id AS stage_archive_id, "
            +"(t.bah IS NOT DISTINCT FROM s.bah AND t.sjh IS NOT DISTINCT FROM s.sjh AND ("+family.payload+")) AS source_equal "
            +"FROM pg_temp."+family.stage+" s LEFT JOIN app."+family.table+" t ON "+family.join
            +" ORDER BY s.seq LIMIT "+(LIMIT+1));
        if(actual.size()>LIMIT)throw new BudgetExceeded();
        Map<Integer,List<Map<String,Object>>> byRow=new HashMap<>();
        for(var row:actual)byRow.computeIfAbsent((Integer)row.get("source_row"),k->new ArrayList<>()).add(row);
        if(!byRow.keySet().equals(new HashSet<>(plans.stream().map(Plan::row).toList())) || byRow.size()!=plans.size())
            throw new IllegalStateException("shadow row coverage changed");
        List<Comparison> result=new ArrayList<>();
        for(var p:plans){
            var rows=byRow.getOrDefault(p.row(),List.of());
            boolean sourceMatch=false;
            Long fk=null;
            if(rows.size()==1){
                var row=rows.getFirst();
                fk=(Long)row.get("archive_id");
                sourceMatch=row.get("id")!=null && Boolean.TRUE.equals(row.get("source_equal"))
                    && Objects.equals(fk,row.get("stage_archive_id"));
            }
            // Identity and source/staging disagreements are independent evidence.
            if(!sourceMatch)result.add(new Comparison(p.row(),Reason.SOURCE_MISMATCH));
            switch(p.state()){
                case "UNIQUE_MATCH" -> {
                    if(!Objects.equals(fk,p.expected()))result.add(new Comparison(p.row(),Reason.TARGET_DIVERGED));
                    else if(sourceMatch)result.add(new Comparison(p.row(),Reason.MATCH_REVIEW_ONLY));
                }
                case "NO_MATCH" -> result.add(new Comparison(p.row(),Reason.CREATION_REVIEW_REQUIRED));
                default -> result.add(new Comparison(p.row(),Reason.IDENTITY_REVIEW_REQUIRED));
            }
        }
        return List.copyOf(result);
    }
    /** Only categorical differences, batch UUID and input ordinal; no medical identifiers or values. */
    void register(UUID batch,Family family,List<Comparison> results){
        if(!enabled)return;
        for(var r:results)if(r.reason()!=Reason.MATCH_REVIEW_ONLY)
            db.update("INSERT INTO app.mrr_test_w4_difference(batch_id,family,source_row,reason) VALUES (?,?,?,?)",
                batch,family.name(),r.row(),r.reason().name());
    }
}
