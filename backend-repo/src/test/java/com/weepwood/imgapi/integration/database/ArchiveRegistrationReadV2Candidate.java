package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/** Isolated V2 registration observation, not a public DTO or confirmed authority.
 * All filters run AFTER whole-source eligibility on a bounded master window. */
final class ArchiveRegistrationReadV2Candidate {
    static final String VERSION="2", SEMANTICS="STATISTICS_SOURCE_CANDIDATE";
    enum Field { PATIENT_ID,PATIENT_NAME,INPATIENT_DEPARTMENT,DEVICE_ID,OPERATOR_NO,ARCHIVE_TYPE,ARCHIVE_DATE,DISCHARGE_DATE,PAGE_COUNT }
    record Values(String patientId,String patientName,String department,String device,String operator,String type,
                  LocalDate archiveDate,LocalDate dischargeDate,Integer pages){
        List<String> cells(){return Arrays.asList(patientId,patientName,department,device,operator,type,
            Objects.toString(archiveDate,null),Objects.toString(dischargeDate,null),Objects.toString(pages,null));}
    }
    record Row(String archiveId,String bah,String sjh,String state,String sourceId,Values values){
        List<String> cells(){
            var result=new ArrayList<>(Arrays.asList(VERSION,SEMANTICS,archiveId,bah,sjh,state,sourceId));
            result.addAll(values==null?Collections.nCopies(9,null):values.cells());return result;
        }
    }
    record Page(String upperId,String nextCursor,int examined,List<Row> rows){}
    record Export(Page page,String csv){}
    record Filter(Map<Field,String> equals,String keyword,LocalDate from,LocalDate to){
        Filter {
            equals=Map.copyOf(equals);
            if(equals.values().stream().anyMatch(v->v.isBlank()||v.length()>200)||keyword!=null&&(keyword.isBlank()||keyword.length()>200)||from!=null&&to!=null&&from.isAfter(to))
                throw new IllegalArgumentException("invalid filter");
        }
        static Filter all(){return new Filter(Map.of(),null,null,null);}
        boolean active(){return !equals.isEmpty()||keyword!=null||from!=null||to!=null;}
        boolean matches(Row row){
            if(!active())return true;
            if(row.values==null)return false;
            var values=row.values.cells();
            for(var e:equals.entrySet())if(!e.getValue().equals(values.get(e.getKey().ordinal())))return false;
            if(keyword!=null){
                String k=keyword.toLowerCase(Locale.ROOT);
                if(java.util.stream.Stream.of(row.values.patientName,row.values.department,row.values.device,row.values.operator)
                    .filter(Objects::nonNull).noneMatch(v->v.toLowerCase(Locale.ROOT).contains(k)))return false;
            }
            LocalDate date=row.values.archiveDate;
            return (from==null||date!=null&&!date.isBefore(from))&&(to==null||date!=null&&!date.isAfter(to));
        }
    }
    static final List<String> HEADERS=List.of("schema_version","attribute_source","archive_id","bah","sjh","selection_state","statistics_source_id",
        "patient_id","patient_name","inpatient_department","device_id","operator_no","archive_type","archive_date","discharge_date","page_count");
    private final JdbcTemplate db;
    private final MedicalAccess access;
    private final TransactionTemplate tx;
    private final boolean enabled;
    ArchiveRegistrationReadV2Candidate(JdbcTemplate db,MedicalAccess access,PlatformTransactionManager manager){this(db,access,manager,false);}
    ArchiveRegistrationReadV2Candidate(JdbcTemplate db,MedicalAccess access,PlatformTransactionManager manager,boolean enabled){
        this.db=db;this.access=access;this.enabled=enabled;
        tx=new TransactionTemplate(manager);tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setTimeout(5);
    }
    private void authorize(){
        if(!enabled)throw new BusinessException(503,"candidate disabled");
        var actor=AuthContext.getCurrentUser();
        if(actor==null||actor.getId()==null)throw new BusinessException(401,"login required");
        access.require(actor.getId(),"system:manage","record:manage","record:read");
        db.execute("SET LOCAL statement_timeout='4s'");db.execute("SET LOCAL lock_timeout='1s'");
    }
    private static final String SELECT="""
        WITH master_window AS MATERIALIZED (
            SELECT id,bah,sjh FROM app.mr_archive WHERE id>? AND id<=? ORDER BY id LIMIT ?
        )
        SELECT a.id::text AS archive_id,a.bah,a.sjh,c.selection_state,c.rule_version,
            s.id::text AS source_id,
            nullif(btrim(s.patientid),'') AS patient_id,nullif(btrim(s.patientname),'') AS patient_name,
            nullif(btrim(s.inpatientdepartment),'') AS department,nullif(btrim(s.cid),'') AS device,
            nullif(btrim(s.openerno),'') AS operator,nullif(btrim(s.type),'') AS archive_type,
            app.try_parse_date(s.date) AS archive_date,app.try_parse_date(s.dischargedate) AS discharge_date,s.pages
        FROM master_window a CROSS JOIN LATERAL app.archive_statistics_candidate_v1(a.id) c
        LEFT JOIN app.mr_statistics s ON c.selection_state='SINGLE_SOURCE_CANDIDATE'
            AND c.rule_version=1 AND s.id=c.candidate_statistics_id AND s.archive_id=a.id
        ORDER BY a.id
        """;
    private List<Row> window(long after,long upper,int limit){
        return db.query(SELECT,(r,n)->{
            String state=r.getString("selection_state"),source=r.getString("source_id");
            boolean eligible="SINGLE_SOURCE_CANDIDATE".equals(state);
            if(r.getInt("rule_version")!=1||eligible!=(source!=null))throw new IllegalStateException("candidate contract mismatch");
            Values v=eligible?new Values(r.getString("patient_id"),r.getString("patient_name"),r.getString("department"),
                r.getString("device"),r.getString("operator"),r.getString("archive_type"),
                r.getObject("archive_date",LocalDate.class),r.getObject("discharge_date",LocalDate.class),r.getObject("pages",Integer.class)):null;
            return new Row(r.getString("archive_id"),r.getString("bah"),r.getString("sjh"),state,source,v);
        },after,upper,limit);
    }
    Row detail(long id){
        if(id<=0)throw new IllegalArgumentException("invalid id");
        return tx.execute(t->{authorize();return window(id-1,id,1).stream().findFirst().orElse(null);});
    }
    private Page readPage(long after,Long upper,int limit,Filter filter){
        if(after<0||limit<1||limit>50||after!=0&&upper==null||upper!=null&&upper<after)throw new IllegalArgumentException("invalid cursor");
        long high=upper==null?db.queryForObject("SELECT coalesce(max(id),0) FROM app.mr_archive",Long.class):upper;
        var observed=window(after,high,limit+1);
        var examined=observed.subList(0,Math.min(limit,observed.size()));
        return new Page(Long.toString(high),observed.size()>limit?examined.getLast().archiveId:null,
            examined.size(),examined.stream().filter(filter::matches).toList());
    }
    Page page(long after,Long upper,int limit,Filter filter){
        return tx.execute(t->{authorize();return readPage(after,upper,limit,filter);});
    }
    Export export(long after,Long upper,int limit,Filter filter){
        return tx.execute(t->{authorize();access.require(AuthContext.getCurrentUser().getId(),"system:manage","record:manage","record:read");
            Page page=readPage(after,upper,limit,filter);
            String csv=csvRow(HEADERS)+page.rows.stream().map(r->csvRow(r.cells())).collect(Collectors.joining());
            return new Export(page,csv);
        });
    }
    private static String csvRow(List<String> cells){
        return cells.stream().map(v->v==null?"":DataExchangeImportSupport.protectSpreadsheetValue(v))
            .map(v->v.indexOf(',')>=0||v.indexOf('"')>=0||v.indexOf('\n')>=0||v.indexOf('\r')>=0
                ?"\""+v.replace("\"","\"\"")+"\"":v).collect(Collectors.joining(","))+"\n";
    }
}
