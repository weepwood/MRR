package com.zjcxph.imgapi.service;

import com.zjcxph.imgapi.security.MedicalAccess;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Unregistered internal candidate. No production schema, route, or authority provider. */
public final class ArchiveIdentityCommandCandidate {
    public enum State { OFF, REJECTED, IN_PROGRESS, COMMITTED }
    public record Command(UUID operationId, UUID materialId, @JsonIgnore Map<String,String> fields) {
        @Override public String toString(){return "ArchiveIdentityCommand[redacted]";}
    }
    public record Result(State state,String reason,@JsonIgnore Long archiveId) {
        @Override public String toString(){return "ArchiveIdentityResult["+state+","+reason+"]";}
    }
    /** Trusted server-side verifier, not a client claim. No production implementation. */
    @FunctionalInterface public interface Authority {
        boolean approved(long actor,UUID materialId,String bahKey,String shelfKey);
    }
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final Authority authority;
    public ArchiveIdentityCommandCandidate(JdbcTemplate jdbc,MedicalAccess access,PlatformTransactionManager manager){
        this(jdbc,access,manager,false,(a,m,b,s)->false);
    }
    public ArchiveIdentityCommandCandidate(JdbcTemplate jdbc,MedicalAccess access,PlatformTransactionManager manager,
                                           boolean enabled,Authority authority){
        this.jdbc=jdbc;this.access=access;this.enabled=enabled;this.authority=Objects.requireNonNull(authority);
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(10);
    }
    private record Admission(boolean fresh,Result result){}
    private record Saved(long actor,String digest,String state,String reason,Long archiveId){}
    private static Result reject(String reason){return new Result(State.REJECTED,reason,null);}
    private static boolean nonzero(UUID id){return id!=null&&!id.equals(new UUID(0,0));}
    private static String hash(String... values){
        try{
            var md=MessageDigest.getInstance("SHA-256");
            for(String value:values){
                if(value==null){md.update((byte)0);continue;}
                md.update((byte)1);
                byte[] b=value.getBytes(StandardCharsets.UTF_8);
                md.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());md.update(b);
            }
            return HexFormat.of().formatHex(md.digest());
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private void budget(){jdbc.execute("SET LOCAL lock_timeout='2s'");jdbc.execute("SET LOCAL statement_timeout='4s'");}
    private Saved saved(UUID id){
        return jdbc.queryForObject("SELECT actor_id,request_digest,state,reason,archive_id FROM app.mrr_w2_command WHERE operation_id=?",
            (rs,n)->new Saved(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getObject(5,Long.class)),id);
    }
    private Result prior(Saved s,long actor,String digest){
        if(s.actor!=actor||!s.digest.equals(digest))return reject("IDEMPOTENCY_CONFLICT");
        return new Result(State.valueOf(s.state),s.reason,s.archiveId);
    }
    public Result create(Command command){
        if(!enabled)return new Result(State.OFF,"DISABLED",null);
        if(command==null||!nonzero(command.operationId)||!nonzero(command.materialId)||command.fields==null)
            return reject("INVALID_COMMAND");
        // A CREATE may own only identity source codes; no supplied id, FK, compatibility or patient fields.
        Map<String,String> fields=new HashMap<>(command.fields);
        if(!Set.of("bah","sjh").containsAll(fields.keySet()))return reject("FIELD_OWNERSHIP");
        String bah=fields.get("bah"),sjh=fields.get("sjh");
        if(bah!=null&&bah.length()>64||sjh!=null&&sjh.length()>64)return reject("CODE_LIMIT");
        UUID id=command.operationId, material=command.materialId;
        String digest=hash("CREATE_MASTER_V1",material.toString(),bah,sjh);
        Admission admission=tx.execute(t->{
            budget();long actor=access.requireCurrentWrite("system:manage","record:manage").getId();
            int inserted=jdbc.update("""
                INSERT INTO app.mrr_w2_command(operation_id,actor_id,request_digest,state,reason)
                VALUES (?,?,?,'IN_PROGRESS','ADMITTED') ON CONFLICT(operation_id) DO NOTHING
                """,id,actor,digest);
            if(inserted==0)return new Admission(false,prior(saved(id),actor,digest));
            jdbc.update("INSERT INTO app.mrr_w2_event(operation_id,phase,observation) VALUES (?,'INTENT','ADMITTED')",id);
            return new Admission(true,new Result(State.IN_PROGRESS,"ADMITTED",null));
        });
        if(!admission.fresh)return admission.result;
        // Only the original admission can execute. A crash leaves durable IN_PROGRESS; retries never re-run.
        return tx.execute(t->{
            budget();long actor=access.requireCurrentWrite("system:manage","record:manage").getId();
            Saved s=saved(id);
            if(s.actor!=actor||!s.digest.equals(digest)||!s.state.equals("IN_PROGRESS"))throw new IllegalStateException("Command admission changed");
            // Candidate-only conservative table fence: blocks legacy writers during check+insert.
            // It does not make later legacy writes obey our invariant; never enable mixed writes.
            jdbc.execute("LOCK TABLE app.mr_archive IN SHARE ROW EXCLUSIVE MODE");
            var key=jdbc.queryForMap("SELECT * FROM app.archive_identity_key_v1(?,?)",bah,sjh);
            if(!"COMPLETE".equals(key.get("identity_state")))return finish(id,reject(String.valueOf(key.get("identity_state"))));
            String b=(String)key.get("bah_key"), shelf=(String)key.get("shelf_key");
            var resolved=jdbc.queryForMap("SELECT resolution_state,archive_id FROM app.resolve_archive_identity_v1(?,?)",bah,sjh);
            String resolution=(String)resolved.get("resolution_state");
            if(!"NO_MATCH".equals(resolution))return finish(id,reject(resolution.equals("UNIQUE_MATCH")?"EXISTING_MASTER":resolution));
            if(!authority.approved(actor,material,b,shelf))return finish(id,reject("AUTHORITY_REQUIRED"));
            if(jdbc.update("INSERT INTO app.mrr_w2_claim(shelf_key,operation_id) VALUES (?,?) ON CONFLICT(shelf_key) DO NOTHING",shelf,id)!=1)
                return finish(id,reject("CLAIM_CONFLICT"));
            long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES (NULLIF(BTRIM(?),''),NULLIF(BTRIM(?),'')) RETURNING id",Long.class,bah,sjh);
            var current=jdbc.queryForMap("SELECT resolution_state,archive_id FROM app.resolve_archive_identity_v1(?,?)",bah,sjh);
            if(!"UNIQUE_MATCH".equals(current.get("resolution_state"))||!Objects.equals(current.get("archive_id"),archive))
                throw new IllegalStateException("Identity postcondition failed");
            return finish(id,new Result(State.COMMITTED,"CREATED",archive));
        });
    }
    private Result finish(UUID id,Result r){
        if(jdbc.update("UPDATE app.mrr_w2_command SET state=?,reason=?,archive_id=? WHERE operation_id=? AND state='IN_PROGRESS'",
                r.state.name(),r.reason,r.archiveId,id)!=1)throw new IllegalStateException("Command state changed");
        jdbc.update("INSERT INTO app.mrr_w2_event(operation_id,phase,observation) VALUES (?,'OUTCOME',?)",id,r.state.name());
        return r;
    }
}
