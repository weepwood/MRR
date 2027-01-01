package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.ExternalScopeFixture;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.config.IntegrationProperties;
import com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.ExternalArchiveGrant;
import com.weepwood.imgapi.service.ExternalArchiveAccessService;
import com.weepwood.imgapi.service.ImageContentService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.impl.ImageContentServiceImpl;
import com.weepwood.imgapi.storage.LocalImageStorage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Default-OFF isolated facade around actual ticket/session and local image services.
 * No production registration. All issuance in this lab is by a trusted synthetic issuer.
 */
@org.springframework.test.context.TestPropertySource(properties="mybatis.configuration.map-underscore-to-camel-case=true")
@org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
class ArchiveExternalVersionFenceExperiment extends ArchiveMasterLifecycleExperiment {
    static final String V="app.mrr_test_external_binding", D="app.mrr_test_external_drain", I="app.mrr_test_image_digest", K="app.mrr_test_large_version", R="app.mrr_test_rejection";
    @TempDir Path root;
    final String client="synthetic-ld-fence-"+UUID.randomUUID();
    final ObjectMapper json=new ObjectMapper();
    ExternalArchiveAccessService external;
    ImageContentService images;
    boolean externalGuarded,fenceEnabled;
    record Bound(long master,long generation,String scope,String key){}

    @BeforeEach void setupExternal(){
        assertThat(Boolean.getBoolean("mrr.test.external.fence.synthetic")).isTrue();
        assertThat(masterGuarded).isTrue();
        externalGuarded=true;
        db.execute("""
            CREATE TABLE app.mrr_test_external_binding(
              kind text NOT NULL CHECK(kind IN ('TICKET','SESSION')),
              credential_hash char(64) NOT NULL,
              master_id bigint NOT NULL REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
              generation bigint NOT NULL, scope_hash text NOT NULL, code_key text NOT NULL,
              PRIMARY KEY(kind,credential_hash,master_id),
              UNIQUE(kind,credential_hash,code_key));
            CREATE TABLE app.mrr_test_external_drain(
              master_id bigint PRIMARY KEY REFERENCES app.mr_archive(id) ON DELETE RESTRICT,
              generation bigint NOT NULL);
            CREATE TABLE app.mrr_test_image_digest(
              session_hash text NOT NULL, scan_id integer NOT NULL, digest text NOT NULL,
              PRIMARY KEY(session_hash,scan_id));
            CREATE TABLE app.mrr_test_large_version(
              kind text NOT NULL CHECK(kind IN ('TICKET','SESSION')),
              credential_hash text NOT NULL, scan_id integer NOT NULL,
              bytes bigint NOT NULL CHECK(bytes>0), digest text NOT NULL,
              PRIMARY KEY(kind,credential_hash,scan_id));
            CREATE TABLE app.mrr_test_rejection(
              trace text NOT NULL, phase text NOT NULL, stage text NOT NULL,
              client text NOT NULL, result text NOT NULL,
              PRIMARY KEY(trace,phase),
              CHECK((phase='INTENT' AND result='ATTEMPT') OR (phase='OUTCOME' AND result='DENIED')));
            """);
        var settings=new ImageProperties();settings.setBasePath(root.toString());
        images=new ImageContentServiceImpl(contentMapper,new LocalImageStorage(settings));
        external=new ExternalArchiveAccessService(ExternalScopeFixture.enabled(client),ExternalScopeFixture.stableScans(),externalMapper,json,
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.ArchiveHistoryService.class));
        ReflectionTestUtils.setField(external,"strictIntent",true);
        var req=new MockHttpServletRequest();
        req.setAttribute("requestId","synthetic-fence-"+UUID.randomUUID());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }
    @AfterEach void cleanupExternal(){
        if(!externalGuarded)return;
        RequestContextHolder.resetRequestAttributes();
        db.update("DELETE FROM app.mr_external_archive_access_log WHERE client_id=?",client);
        db.update("DELETE FROM app.mr_external_archive_session WHERE client_id=?",client);
        db.update("DELETE FROM app.mr_external_archive_ticket WHERE client_id=?",client);
        db.execute("DROP TABLE IF EXISTS "+R+","+K+","+I+","+D+","+V);
    }
    BusinessException denied(){return new BusinessException(401,"synthetic credential stale or unavailable");}
    void on(){if(!fenceEnabled)throw new BusinessException(503,"synthetic fence OFF");}
    boolean draining(long id){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+D+" WHERE master_id=?)",Boolean.class,id));
    }
    Bound current(long id){
        if(!"ACTIVE".equals(status(id))||draining(id))throw denied();
        var code=db.queryForMap("SELECT bah,sjh FROM app.mr_archive WHERE id=?",id);
        String bah=(String)code.get("bah"),sjh=(String)code.get("sjh");
        var resolved=db.queryForObject("SELECT archive_id FROM app.resolve_archive_identity_v1(?,?)",Long.class,bah,sjh);
        if(!Objects.equals(resolved,id))throw denied();
        return new Bound(id,generation(id),scopeHash(id),ExternalArchiveGrant.keyOf(bah,sjh));
    }
    void bind(String kind,String token,List<Bound> bindings){
        for(var b:bindings)db.update("INSERT INTO "+V+" VALUES (?,?,?,?,?,?)",kind,hash(token),b.master,b.generation,b.scope,b.key);
    }
    List<Bound> validate(String kind,String token){
        on();if(token==null||token.isBlank())throw denied();
        var rows=db.query("SELECT master_id,generation,scope_hash,code_key FROM "+V+" WHERE kind=? AND credential_hash=? ORDER BY master_id",
            (r,n)->new Bound(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4)),kind,hash(token));
        if(rows.isEmpty())throw denied();
        for(var row:rows)if(!row.equals(current(row.master)))throw denied();
        return rows;
    }
    void exactGrant(ExternalArchiveGrant grant,List<Bound> rows){
        var keys=new HashSet<String>();for(var row:rows)keys.add(row.key);
        if(grant==null||!grant.clientId().equals(client)||!grant.allowedKeys().equals(keys)||grant.cases().size()!=rows.size())throw denied();
    }
    String issueTicket(long... masters){return issueTicketInternal(null,masters);}
    String issueLargeTicket(int scan,long master){return issueTicketInternal(scan,master);}
    String issueTicketInternal(Integer versionScan,long... masters){
        on();return tx.execute(t->{
            locks();
            if(masters.length==0||masters.length>16||Arrays.stream(masters).distinct().count()!=masters.length)throw denied();
            var bindings=Arrays.stream(masters).sorted().mapToObj(this::current).toList();
            var cases=new ArrayList<ExternalArchiveCaseDTO>();
            for(long id:masters){
                var code=db.queryForMap("SELECT bah,sjh FROM app.mr_archive WHERE id=?",id);
                cases.add(new ExternalArchiveCaseDTO((String)code.get("bah"),(String)code.get("sjh"),null,null,null));
            }
            String token=UUID.randomUUID().toString();
            try{
                String payload=json.writeValueAsString(ExternalScopeFixture.scope(cases));
                if(externalMapper.insertTicket(hash(token),client,"synthetic",false,payload,LocalDateTime.now().plusMinutes(2),"127.0.0.1")!=1)throw denied();
            }catch(com.fasterxml.jackson.core.JsonProcessingException ex){throw new IllegalStateException(ex);}
            bind("TICKET",token,bindings);
            if(versionScan!=null){
                var grant=new ExternalArchiveGrant(client,"synthetic",false,0,cases);
                var v=largeVersion(versionScan,grant,bindings);
                saveLargeVersion("TICKET",token,versionScan,v);
            }
            return token;
        });
    }
    String exchange(String ticket){return exchange(ticket,null);}
    String exchange(String ticket,Integer snapshotScan){return exchangeInternal(ticket,snapshotScan,false);}
    String exchangeLarge(String ticket,int scan){return exchangeInternal(ticket,scan,true);}
    String exchangeInternal(String ticket,Integer snapshotScan,boolean large){
        return tx.execute(t->{
            locks();var bindings=validate("TICKET",ticket);
            if(!large&&hasLargeVersion("TICKET",ticket))throw denied();
            var session=external.consumeTicket(ticket,"127.0.0.1");
            exactGrant(session.grant(),bindings);
            // Carry the admitted snapshot forward, never refresh old evidence during exchange.
            bind("SESSION",session.token(),bindings);
            if(large){
                var expected=loadLargeVersion("TICKET",ticket,snapshotScan);
                if(!expected.equals(largeVersion(snapshotScan,session.grant(),bindings)))throw denied();
                saveLargeVersion("SESSION",session.token(),snapshotScan,expected);
            }else if(snapshotScan!=null){
                try(var content=images.openExternal(snapshotScan,session.grant()).content()){
                    byte[] bytes=boundedSnapshot(content);
                    if(db.update("INSERT INTO "+I+" VALUES (?,?,?)",hash(session.token()),snapshotScan,byteDigest(bytes))!=1)
                        throw denied();
                }catch(IOException e){throw new java.io.UncheckedIOException(e);}
            }
            return session.token();
        });
    }
    ExternalArchiveGrant validateSession(String token,List<Bound> bindings){
        var grant=external.requireSession(token);exactGrant(grant,bindings);return grant;
    }
    void sessionCheck(String token){
        tx.executeWithoutResult(t->{locks();validateSession(token,validate("SESSION",token));});
    }
    void drain(long... masters){
        on();tx.executeWithoutResult(t->{
            authorized();locks();
            for(long id:masters){
                if(!"ACTIVE".equals(status(id)))throw denied();
                db.update("INSERT INTO "+D+" VALUES (?,?) ON CONFLICT DO NOTHING",id,generation(id));
            }
        });
    }
    void reopenAfterCommit(long id){
        tx.executeWithoutResult(t->{
            authorized();locks();
            if(!"ACTIVE".equals(status(id))||openCount(id)!=0||
                db.update("DELETE FROM "+D+" WHERE master_id=? AND generation<?",id,generation(id))!=1)
                throw new IllegalStateException("NOT_DRAINED_OR_NOT_COMMITTED");
        });
    }
    long openCount(long id){
        return db.queryForObject("SELECT count(*) FROM "+T+" WHERE master_id=? AND stage='EXTERNAL_IMAGE' AND state='OPEN'",Long.class,id);
    }
    long mutate(MasterPlan p,boolean fail){return mutate(p,fail,()->{});}
    long mutate(MasterPlan p,boolean fail,Runnable afterLock){
        // Candidate master execution requires admission closed on both affected IDs.
        tx.executeWithoutResult(t->{
            authorized();locks();
            if(!draining(p.from())||(p.target()!=null&&!draining(p.target())))throw new IllegalStateException("DRAIN_REQUIRED");
        });
        return applyMaster(p,fail,afterLock);
    }
    final class Opened implements AutoCloseable{
        final UUID lease;
        private final ImageContentService.ImageContent content;
        private boolean resourceClosed,leaseConfirmed,completed;
        private final ExternalArchiveGrant grant;
        private final int scan;
        private final String trace;
        Opened(UUID lease,ImageContentService.ImageContent content,ExternalArchiveGrant grant,int scan,String trace){
            this.lease=lease;this.content=content;this.grant=grant;this.scan=scan;this.trace=trace;
        }
        synchronized byte[] readAll()throws IOException{
            if(resourceClosed)throw new IOException("closed");
            byte[] bytes=content.inputStream().readAllBytes();completed=true;return bytes;
        }
        synchronized void copyTo(OutputStream target)throws IOException{
            if(resourceClosed)throw new IOException("closed");
            content.inputStream().transferTo(target);completed=true;
        }
        @Override public synchronized void close()throws IOException{
            if(leaseConfirmed)return;
            if(!resourceClosed){content.close();resourceClosed=true;} // Close the real resource first.
            tx.executeWithoutResult(t->{
                locks();
                String state=db.queryForObject("SELECT state FROM "+T+" WHERE id=? FOR UPDATE",String.class,lease);
                if("DONE".equals(state))return; // Durable confirmation after acknowledgement loss.
                if(!"OPEN".equals(state)||db.update("UPDATE "+T+" SET state='DONE' WHERE id=? AND state='OPEN'",lease)!=1)
                    throw new IllegalStateException("LEASE_NOT_CONFIRMED");
                if(externalMapper.insertAccessLog(grant.clientId(),grant.externalUserId(),null,null,"IMAGE",scan,
                    "127.0.0.1",null,completed?"SUCCESS":"FAILED",trace,null)!=1)
                    throw new IllegalStateException("OUTCOME_NOT_CONFIRMED");
            });
            leaseConfirmed=true;
        }
    }
    static byte[] boundedSnapshot(ImageContentService.ImageContent content)throws IOException{
        byte[] bytes=content.inputStream().readNBytes(65537);
        if(bytes.length>65536||bytes.length==0)throw new IOException("Synthetic snapshot exceeds budget");
        return bytes;
    }
    static String byteDigest(byte[] bytes){
        try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    Opened open(String token,int scan){return open(token,scan,false,()->{});}
    Opened open(String token,int scan,boolean snapshot,Runnable afterCheck){return openInternal(token,scan,snapshot,false,afterCheck);}
    Opened openLarge(String token,int scan,Runnable afterCheck){return openInternal(token,scan,false,true,afterCheck);}
    Opened openInternal(String token,int scan,boolean snapshot,boolean large,Runnable afterCheck){
        var opened=new AtomicReference<ImageContentService.ImageContent>();
        try{
            return tx.execute(t->{
                locks();var bindings=validate("SESSION",token);var grant=validateSession(token,bindings);
                if(!large&&hasLargeVersion("SESSION",token))throw denied();
                var matches=db.queryForList("SELECT archive_id,bah,sjh,uploadflag FROM app.mr_scan WHERE id=?",scan);
                if(matches.size()!=1)throw denied();
                var row=matches.getFirst();
                Long id=(Long)row.get("archive_id");
                String key=ExternalArchiveGrant.keyOf((String)row.get("bah"),(String)row.get("sjh"));
                if(id==null||bindings.stream().noneMatch(b->b.master==id&&b.key.equals(key)))throw denied();
                if(!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
                    ||!(attrs.getRequest().getAttribute("requestId") instanceof String trace)||trace.isBlank())throw denied();
                String digest=null;
                if(snapshot){
                    var digests=db.queryForList("SELECT digest FROM "+I+" WHERE session_hash=? AND scan_id=?",String.class,hash(token),scan);
                    if(digests.size()!=1)throw denied();
                    digest=digests.getFirst();
                }
                var largeExpected=large?loadLargeVersion("SESSION",token,scan):null;
                afterCheck.run(); // Under the same DB locks as validation and lease insertion.
                external.requireAuditIntent(grant,(String)row.get("bah"),(String)row.get("sjh"),"IMAGE",scan,"127.0.0.1");
                var content=images.openExternal(scan,grant).content();opened.set(content);
                if(snapshot){
                    byte[] bytes;
                    try(var source=content){bytes=boundedSnapshot(source);}
                    catch(IOException e){throw new java.io.UncheckedIOException(e);}
                    opened.set(null); // Source was closed before any immutable snapshot can be admitted.
                    if(!byteDigest(bytes).equals(digest))throw denied();
                    content=new ImageContentService.ImageContent(new ByteArrayInputStream(bytes),content.filename(),content.mediaType(),(long)bytes.length);
                    opened.set(content);
                }
                if(large){
                    ArchiveLargeSnapshot sealed;
                    try(var source=content){
                        sealed=ArchiveLargeSnapshot.capture(root,source);
                        opened.set(sealed.content(source)); // Own the snapshot even if source close fails.
                    }catch(IOException e){throw new java.io.UncheckedIOException(e);}
                    content=opened.get();
                    if(!sealed.version.equals(largeExpected))throw denied();
                }
                UUID lease=UUID.randomUUID();
                db.update("INSERT INTO "+T+" VALUES (?,?,?,?,'EXTERNAL_IMAGE','OPEN','synthetic-image')",lease,id,generation(id),scopeHash(id));
                return new Opened(lease,content,grant,scan,trace);
            });
        }catch(RuntimeException|Error ex){
            // If commit acknowledgement is uncertain, close the handle but do not guess the lease outcome.
            if(opened.get()!=null)try{opened.get().close();}catch(IOException close){ex.addSuppressed(close);}
            throw ex;
        }
    }
    ArchiveLargeSnapshot.Version largeVersion(int scan,ExternalArchiveGrant grant,List<Bound> bindings){
        var id=db.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan);
        if(id==null||bindings.stream().noneMatch(b->b.master==id))throw denied();
        try(var source=images.openExternal(scan,grant).content();
            var sealed=ArchiveLargeSnapshot.capture(root,source)){return sealed.version;}
        catch(IOException e){throw new java.io.UncheckedIOException(e);}
    }
    void saveLargeVersion(String kind,String token,int scan,ArchiveLargeSnapshot.Version version){
        if(db.update("INSERT INTO "+K+" VALUES (?,?,?,?,?)",kind,hash(token),scan,version.length(),version.digest())!=1)throw denied();
    }
    boolean hasLargeVersion(String kind,String token){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+K+" WHERE kind=? AND credential_hash=?)",Boolean.class,kind,hash(token)));
    }
    ArchiveLargeSnapshot.Version loadLargeVersion(String kind,String token,int scan){
        var versions=db.query("SELECT bytes,digest FROM "+K+" WHERE kind=? AND credential_hash=? AND scan_id=?",
            (r,n)->new ArchiveLargeSnapshot.Version(r.getLong(1),r.getString(2)),kind,hash(token),scan);
        if(versions.size()!=1)throw denied();return versions.getFirst();
    }
    // Trusted synthetic caller identity, independent of unverified credentials. No raw token or patient code is stored.
    void rejection(String trace,String stage){
        try{
            tx.executeWithoutResult(t->{
                for(var phase:List.of("INTENT","OUTCOME")){
                    String result=phase.equals("INTENT")?"ATTEMPT":"DENIED";
                    db.update("INSERT INTO "+R+" VALUES (?,?,?,?,?) ON CONFLICT(trace,phase) DO NOTHING",
                        trace,phase,stage,client,result);
                    if(db.queryForObject("SELECT count(*) FROM "+R+" WHERE trace=? AND phase=? AND stage=? AND client=? AND result=?",
                        Long.class,trace,phase,stage,client,result)!=1)throw new IllegalStateException("Rejection mismatch");
                }
            });
        }catch(RuntimeException failure){throw new BusinessException(503,"synthetic rejection audit unavailable");}
    }
    <X> X auditedRejection(String trace,String stage,java.util.function.Supplier<X> action){
        try{return action.get();}
        catch(BusinessException rejected){
            if(rejected.getCode()!=401)throw rejected;
            rejection(trace,stage);throw rejected;
        }
    }
    void rejectionPair(String trace,String stage){
        assertThat(db.queryForList("SELECT phase||':'||result FROM "+R+" WHERE trace=? AND stage=? AND client=? ORDER BY phase",
            String.class,trace,stage,client)).containsExactly("INTENT:ATTEMPT","OUTCOME:DENIED");
    }
    int localScan(long id,String sjh,String name,byte[] bytes)throws IOException{
        int scan=Math.toIntExact(source(Family.SCAN,sjh,id));
        localize(scan,name,bytes);return scan;
    }
    void localize(int scan,String name,byte[] bytes)throws IOException{
        Files.write(root.resolve(name),bytes);
        db.update("UPDATE app.mr_scan SET filename=?,folder='synthetic',source_type='LOCAL',source_ref=? WHERE id=?",name,name,scan);
    }
    void startFence(){initialize();fenceEnabled=true;}
    void reject(org.assertj.core.api.ThrowableAssert.ThrowingCallable action){
        assertThatThrownBy(action).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
    }
    long ticketUnused(String ticket){
        return db.queryForObject("SELECT count(*) FROM app.mr_external_archive_ticket WHERE ticket_hash=? AND used_at IS NULL",Long.class,hash(ticket));
    }

    @Test void ld01And02LegacyReproductionTurnsIntoRejection()throws Exception{
        startFence();int moved=Math.toIntExact(ids.get(Family.SCAN));localize(moved,"moved.png",new byte[]{1,2,3});
        int existing=localScan(b,B,"existing.png",new byte[]{8,9});
        int unrelated=localScan(c,C,"unrelated.png",new byte[]{7});
        String sourceTicket=issueTicket(a),targetTicket=issueTicket(b),multiTicket=issueTicket(b,c);
        String sourceSession=exchange(issueTicket(a)),targetSession=exchange(issueTicket(b)),multiSession=exchange(issueTicket(b,c)),unrelatedSession=exchange(issueTicket(c));
        reject(()->open(targetSession,moved));
        try(var handle=open(targetSession,existing)){
            assertThat(handle.readAll()).containsExactly((byte)8,(byte)9);
            drain(a,b);
            reject(()->open(targetSession,existing));reject(()->exchange(targetTicket));reject(()->issueTicket(b));
            MasterPlan blocked=merge();readyMaster(blocked);String before=masterEvidence();
            assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");
            masterPaired(blocked,"ROLLED_BACK");assertThat(masterEvidence()).isEqualTo(before);
            assertThat(openCount(b)).isEqualTo(1L);
        }
        assertThat(openCount(b)).isZero();
        MasterPlan p=merge();readyMaster(p);mutate(p,false);masterPaired(p,"COMMITTED");
        reopenAfterCommit(b);
        for(String ticket:List.of(sourceTicket,targetTicket,multiTicket)){reject(()->exchange(ticket));assertThat(ticketUnused(ticket)).isEqualTo(1L);}
        for(String session:List.of(sourceSession,targetSession,multiSession)){reject(()->sessionCheck(session));reject(()->open(session,moved));}
        reject(()->issueTicket(a));
        try(var handle=open(unrelatedSession,unrelated)){assertThat(handle.readAll()).containsExactly((byte)7);}
        String fresh=exchange(issueTicket(b));
        try(var handle=open(fresh,moved)){assertThat(handle.readAll()).containsExactly((byte)1,(byte)2,(byte)3);}
        try(var handle=open(fresh,existing)){assertThat(handle.readAll()).containsExactly((byte)8,(byte)9);}
        assertThat(openCount(b)+openCount(c)).isZero();
        System.out.println("LD01_02 FENCE old_ticket=3 old_session=3 old_image=3 drain_admission=3 in_flight_rollback=1 fresh_images=2 unaffected=1");
    }
    @Test void splitAndRawSqlAbaInvalidateBoundCredentials()throws Exception{
        startFence();int moved=Math.toIntExact(ids.get(Family.SCAN));localize(moved,"split.png",new byte[]{4});
        String ticket=issueTicket(a),session=exchange(issueTicket(a));
        long gen=generation(a);
        db.update("UPDATE app.mr_scan SET pages=8 WHERE id=?",moved);
        db.update("UPDATE app.mr_scan SET pages=7 WHERE id=?",moved);
        assertThat(generation(a)).isEqualTo(gen);
        reject(()->exchange(ticket));reject(()->sessionCheck(session));
        String newer=exchange(issueTicket(a));
        drain(a);MasterPlan p=split();readyMaster(p);long child=mutate(p,false);masterPaired(p,"COMMITTED");reopenAfterCommit(a);
        reject(()->open(newer,moved));
        try(var handle=open(exchange(issueTicket(child)),moved)){assertThat(handle.readAll()).containsExactly((byte)4);}
        assertThat(openCount(child)).isZero();
    }
    @Test void unboundExpiredRevokedAndTamperedCredentialsFailClosed()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));localize(scan,"fenced.png",new byte[]{6});
        String validTicket=issueTicket(a),session=exchange(validTicket);
        reject(()->exchange(validTicket)); // Actual mapper one-use fence.
        String raw=UUID.randomUUID().toString();
        String payload=json.writeValueAsString(ExternalScopeFixture.scope(List.of(new ExternalArchiveCaseDTO(BAH,A,null,null,null))));
        externalMapper.insertSession(hash(raw),client,"synthetic",false,payload,LocalDateTime.now().plusMinutes(2),"127.0.0.1");
        reject(()->open(raw,scan));reject(()->sessionCheck(raw));
        String rawTicket=UUID.randomUUID().toString();
        externalMapper.insertTicket(hash(rawTicket),client,"synthetic",false,payload,LocalDateTime.now().plusMinutes(2),"127.0.0.1");
        reject(()->exchange(rawTicket));assertThat(ticketUnused(rawTicket)).isEqualTo(1L);
        external.revokeSession(session);reject(()->open(session,scan));
        String expired=issueTicket(a);db.update("UPDATE app.mr_external_archive_ticket SET expires_at=clock_timestamp()-interval '1 second' WHERE ticket_hash=?",hash(expired));
        reject(()->exchange(expired));assertThat(ticketUnused(expired)).isEqualTo(1L);
        String tampered=issueTicket(a);
        db.update("UPDATE app.mr_external_archive_ticket SET grant_json=CAST(? AS jsonb) WHERE ticket_hash=?",
            json.writeValueAsString(ExternalScopeFixture.scope(List.of(new ExternalArchiveCaseDTO(BAH,B,null,null,null)))),hash(tampered));
        long before=db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client);
        reject(()->exchange(tampered));assertThat(ticketUnused(tampered)).isEqualTo(1L);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client)).isEqualTo(before);
        assertThat(openCount(a)).isZero();
        fenceEnabled=false;
        assertThatThrownBy(()->issueTicket(a)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(503));
    }
    static void raceWait(java.util.concurrent.CountDownLatch latch){
        try{
            if(!latch.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("Race deadline");
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
    }
    void workerTrace(String trace){
        var request=new MockHttpServletRequest();request.setAttribute("requestId",trace);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    void imagePair(String trace,String terminal){
        assertThat(db.queryForList("SELECT result FROM app.mr_external_archive_access_log WHERE client_id=? AND request_id=? AND action='IMAGE' ORDER BY id",String.class,client,trace))
            .containsExactly("INTENT",terminal);
    }
    void lockRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call){
        assertThatThrownBy(call).hasRootCauseInstanceOf(java.sql.SQLException.class)
            .satisfies(ex->{Throwable cause=ex;while(cause.getCause()!=null)cause=cause.getCause();
                assertThat(((java.sql.SQLException)cause).getSQLState()).isEqualTo("55P03");});
    }
    void noNamedSnapshots()throws IOException{
        try(var paths=Files.list(root)){assertThat(paths.filter(p->p.getFileName().toString().startsWith("sealed-")).count()).isZero();}
    }
    ArchiveLargeSnapshot.Version writeLargeFixture(Path file)throws IOException{
        byte[] block=new byte[ArchiveLargeSnapshot.BUFFER];
        var random=new Random(20261212L);var digest=ArchiveLargeSnapshot.sha256();
        long total=40L*1024*1024;
        try(var out=Files.newOutputStream(file)){
            for(long offset=0;offset<total;offset+=block.length){
                random.nextBytes(block);out.write(block);digest.update(block);
            }
        }
        return new ArchiveLargeSnapshot.Version(total,HexFormat.of().formatHex(digest.digest()));
    }
    void flipLargeByte(Path file)throws IOException{
        try(var handle=new RandomAccessFile(file.toFile(),"rw")){
            long offset=33L*1024*1024+17;handle.seek(offset);int old=handle.read();
            if(old<0)throw new EOFException();handle.seek(offset);handle.write(old^1);
        }
    }
    void auditedDenied(String trace,String stage,java.util.function.Supplier<?> attempt){
        reject(()->auditedRejection(trace,stage,attempt));rejectionPair(trace,stage);
    }
    @Test void largeTicketBindingAndImmutableDiskSnapshotWithIndependentRejectionAudit()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));localize(scan,"large.png",new byte[]{1});
        Path file=root.resolve("large.png");
        var original=writeLargeFixture(file);
        long started=System.nanoTime();
        String ticket=issueLargeTicket(scan,a);
        assertThat(loadLargeVersion("TICKET",ticket,scan)).isEqualTo(original);
        noNamedSnapshots();
        long sessions=db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client);
        flipLargeByte(file);
        String exchangeTrace="synthetic-large-exchange-"+UUID.randomUUID();
        auditedDenied(exchangeTrace,"EXCHANGE",()->exchangeLarge(ticket,scan));
        assertThat(ticketUnused(ticket)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client)).isEqualTo(sessions);
        assertThat(db.queryForObject("SELECT count(*) FROM "+K+" WHERE kind='SESSION'",Long.class)).isZero();
        assertThat(loadLargeVersion("TICKET",ticket,scan)).isEqualTo(original);
        auditedDenied(exchangeTrace,"EXCHANGE",()->exchangeLarge(ticket,scan)); // Same trusted operation ID, idempotent denial receipt.
        assertThat(db.queryForObject("SELECT count(*) FROM "+R,Long.class)).isEqualTo(2);
        String bypassTrace="synthetic-large-bypass-"+UUID.randomUUID();
        auditedDenied(bypassTrace,"EXCHANGE",()->exchange(ticket));
        assertThat(ticketUnused(ticket)).isEqualTo(1);
        // Restore the exact content; a newly issued credential is bound at issuance, never refreshed at exchange.
        assertThat(writeLargeFixture(file)).isEqualTo(original);
        String freshTicket=issueLargeTicket(scan,a),session=exchangeLarge(freshTicket,scan);
        assertThat(loadLargeVersion("TICKET",freshTicket,scan)).isEqualTo(original);
        assertThat(loadLargeVersion("SESSION",session,scan)).isEqualTo(original);
        assertThat(ticketUnused(freshTicket)).isZero();
        String openBypass="synthetic-large-open-bypass-"+UUID.randomUUID();
        auditedDenied(openBypass,"OPEN",()->open(session,scan));
        String changedTrace="synthetic-large-race-"+UUID.randomUUID();workerTrace(changedTrace);
        auditedDenied(changedTrace,"OPEN",()->openLarge(session,scan,()->{
            try{flipLargeByte(file);}catch(IOException e){throw new UncheckedIOException(e);}
        }));
        assertThat(openCount(a)).isZero();noNamedSnapshots();
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_access_log WHERE request_id=? AND action='IMAGE'",Long.class,changedTrace)).isZero();
        assertThat(writeLargeFixture(file)).isEqualTo(original);
        String successTrace="synthetic-large-success-"+UUID.randomUUID();workerTrace(successTrace);
        var digest=ArchiveLargeSnapshot.sha256();
        long bytes;
        try(var admitted=openLarge(session,scan,()->{})){
            assertThat(openCount(a)).isEqualTo(1);noNamedSnapshots();
            // Replace live source after admission; only the verified private read-only descriptor is served.
            flipLargeByte(file);
            try(var output=new java.security.DigestOutputStream(OutputStream.nullOutputStream(),digest)){
                var counted=new java.io.FilterOutputStream(output){
                    long count;
                    @Override public void write(byte[] b,int off,int len)throws IOException{out.write(b,off,len);count+=len;}
                    @Override public void write(int b)throws IOException{out.write(b);count++;}
                };
                admitted.copyTo(counted);bytes=counted.count;
            }
        }
        assertThat(bytes).isEqualTo(original.length());
        assertThat(HexFormat.of().formatHex(digest.digest())).isEqualTo(original.digest());imagePair(successTrace,"SUCCESS");
        String staleTrace="synthetic-large-stale-"+UUID.randomUUID();workerTrace(staleTrace);
        auditedDenied(staleTrace,"OPEN",()->openLarge(session,scan,()->{}));
        // Rejection ledger terminal failure rolls back both phases and cannot turn denial into disclosure.
        String unavailable="synthetic-large-audit-fault-"+UUID.randomUUID();workerTrace(unavailable);
        db.execute("ALTER TABLE "+R+" ADD CONSTRAINT synthetic_reject_terminal CHECK (phase<>'OUTCOME') NOT VALID");
        try{
            assertThatThrownBy(()->auditedRejection(unavailable,"OPEN",()->openLarge(session,scan,()->{})))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(503));
            assertThat(db.queryForObject("SELECT count(*) FROM "+R+" WHERE trace=?",Long.class,unavailable)).isZero();
            assertThat(openCount(a)).isZero();
        }finally{db.execute("ALTER TABLE "+R+" DROP CONSTRAINT synthetic_reject_terminal");}
        auditedDenied(unavailable,"OPEN",()->openLarge(session,scan,()->{}));
        // A newly issued ticket for changed content gets a distinct version, not a refresh of the old session.
        var newDigest=ArchiveLargeSnapshot.sha256();
        try(var input=new java.security.DigestInputStream(Files.newInputStream(file),newDigest)){
            assertThat(input.transferTo(OutputStream.nullOutputStream())).isEqualTo(original.length());
        }
        var revised=new ArchiveLargeSnapshot.Version(original.length(),HexFormat.of().formatHex(newDigest.digest()));
        assertThat(revised).isNotEqualTo(original);
        String revisedTicket=issueLargeTicket(scan,a),revisedSession=exchangeLarge(revisedTicket,scan);
        assertThat(loadLargeVersion("TICKET",revisedTicket,scan)).isEqualTo(revised);
        assertThat(loadLargeVersion("SESSION",revisedSession,scan)).isEqualTo(revised);
        assertThat(loadLargeVersion("SESSION",session,scan)).isEqualTo(original);
        String revisedTrace="synthetic-large-revised-"+UUID.randomUUID();workerTrace(revisedTrace);
        var streamed=ArchiveLargeSnapshot.sha256();
        try(var admitted=openLarge(revisedSession,scan,()->{});
            var sink=new java.security.DigestOutputStream(OutputStream.nullOutputStream(),streamed)){
            admitted.copyTo(sink);
        }
        assertThat(HexFormat.of().formatHex(streamed.digest())).isEqualTo(revised.digest());imagePair(revisedTrace,"SUCCESS");
        String oldAgain="synthetic-large-old-again-"+UUID.randomUUID();workerTrace(oldAgain);
        auditedDenied(oldAgain,"OPEN",()->openLarge(session,scan,()->{}));
        assertThat(db.queryForObject("SELECT count(*) FROM "+R,Long.class)).isEqualTo(14);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_access_log WHERE client_id=? AND action='IMAGE'",Long.class,client)).isEqualTo(4);
        // Oversize issuance must roll back the actual ticket and binding; a sparse synthetic file is sufficient.
        long tickets=db.queryForObject("SELECT count(*) FROM app.mr_external_archive_ticket WHERE client_id=?",Long.class,client);
        long bindings=db.queryForObject("SELECT count(*) FROM "+V,Long.class);
        try(var oversized=new RandomAccessFile(file.toFile(),"rw")){oversized.setLength(ArchiveLargeSnapshot.LIMIT+1);}
        assertThatThrownBy(()->issueLargeTicket(scan,a)).isInstanceOf(UncheckedIOException.class);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_ticket WHERE client_id=?",Long.class,client)).isEqualTo(tickets);
        assertThat(db.queryForObject("SELECT count(*) FROM "+V,Long.class)).isEqualTo(bindings);
        assertThat(db.queryForObject("SELECT count(*) FROM "+K,Long.class)).isEqualTo(5);
        assertThat(openCount(a)).isZero();noNamedSnapshots();
        System.out.printf("LD02 LARGE_SNAPSHOT bytes=%d digest=%s buffer=%d ticket_bindings=3 session_bindings=2 exchange_rollback=1 legacy_bypass_reject=2 check_open_reject=1 stale_retry_reject=2 immutable_stream=1 revised_stream=1 reject_pairs=7 replay_noop=1 audit_failure=1 audit_retry=1 oversize_issue_rollback=1 success_pairs=2 open=0 elapsed_ms=%d%n",
            bytes,original.digest(),ArchiveLargeSnapshot.BUFFER,(System.nanoTime()-started)/1000000);
    }
    record StorageVersion(long generation,String key,int bytes,String digest){}
    static final String SV="app.mrr_test_storage_version", SC="app.mrr_test_storage_current", SB="app.mrr_test_storage_binding";
    StorageVersion storedVersion(String kind,long generation){
        return db.queryForObject("SELECT generation,object_key,bytes,digest FROM "+SV+" WHERE kind=? AND generation=?",
            (r,n)->new StorageVersion(r.getLong(1),r.getString(2),r.getInt(3),r.getString(4)),kind,generation);
    }
    long currentStorage(String kind){return db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=?",Long.class,kind);}
    StorageVersion publishStorage(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,
        com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind kind,long expected,byte[] bytes)throws IOException{
        long next=Math.addExact(expected,1);String key="v"+next+"-"+UUID.randomUUID();
        // Reject stale writers before staging; immutable key publication is serialized by the pointer row.
        return tx.execute(t->{
            long current=db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=? FOR UPDATE",Long.class,kind.name());
            if(current!=expected)throw denied();
            try{store.put(kind,key,bytes);}catch(IOException failure){throw new UncheckedIOException(failure);}
            if(db.update("UPDATE "+SC+" SET generation=? WHERE kind=? AND generation=?",next,kind.name(),expected)!=1)throw denied();
            if(db.update("INSERT INTO "+SV+" VALUES (?,?,?,?,?)",kind.name(),next,key,bytes.length,byteDigest(bytes))!=1)throw denied();
            return storedVersion(kind.name(),next);
        });
    }
    UUID bindStorage(String kind){
        return tx.execute(t->{
            long gen=db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=? FOR UPDATE",Long.class,kind);
            UUID credential=UUID.randomUUID();
            db.update("INSERT INTO "+SB+" VALUES (?,?,?)",credential,kind,gen);return credential;
        });
    }
    InputStream openStorage(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,
        com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind kind,UUID token){
        var handle=new AtomicReference<InputStream>();
        try{
            return tx.execute(t->{
                long current=db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=? FOR UPDATE",Long.class,kind.name());
                var bound=db.queryForList("SELECT generation FROM "+SB+" WHERE credential=? AND kind=?",Long.class,token,kind.name());
                if(bound.size()!=1||bound.getFirst()!=current)throw denied();
                var version=storedVersion(kind.name(),current);
                try{var stream=store.open(kind,version.key());handle.set(stream);return stream;}
                catch(IOException failure){throw new UncheckedIOException(failure);}
            });
        }catch(RuntimeException|Error failure){
            if(handle.get()!=null)try{handle.get().close();}catch(IOException close){failure.addSuppressed(close);}
            throw failure;
        }
    }
    byte[] interruptedStorage(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,
        com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind kind,UUID token)throws Exception{
        store.fault(kind);
        var received=new ByteArrayOutputStream();
        try(var input=openStorage(store,kind,token)){
            assertThatThrownBy(()->input.transferTo(received)).isInstanceOf(IOException.class);
        }
        store.assertIdle();
        assertThat(received.size()).isEqualTo(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.PREFIX);
        return received.toByteArray();
    }
    void rejectStorage(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,
        com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind kind,UUID token){
        int opens=store.opens(kind);String trace="synthetic-storage-denied-"+UUID.randomUUID();
        auditedDenied(trace,"STORAGE_OPEN",()->openStorage(store,kind,token));
        assertThat(store.opens(kind)).isEqualTo(opens);
    }
    static final String SP="app.mrr_test_storage_publication";
    // Both immutable objects are staged before a single PostgreSQL visibility commit.
    // The operation receipt is committed with the pointers, not with the client acknowledgement.
    long publishPair(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,long expected,UUID operation,
        byte[] bytes,boolean failSecond,Runnable beforeCommit){
        return tx.execute(t->{
            for(var kind:com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.values())
                db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=? FOR UPDATE",Long.class,kind.name());
            var receipts=db.queryForList("SELECT generation FROM "+SP+" WHERE operation=? AND expected=? AND digest=?",
                Long.class,operation,expected,byteDigest(bytes));
            if(!receipts.isEmpty())return receipts.getFirst();
            if(db.queryForObject("SELECT count(*) FROM "+SP+" WHERE operation=?",Long.class,operation)!=0)throw denied();
            for(var kind:com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.values())
                if(currentStorage(kind.name())!=expected)throw denied();
            long next=Math.addExact(expected,1);
            for(var kind:com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.values()){
                String name=kind.name(),key="v"+next+"-"+UUID.randomUUID();
                // Force an actual CREATE_NEW failure on the second resource, not a fake DB failure.
                if(failSecond&&name.equals("OSS"))key=storedVersion(name,expected).key();
                try{store.put(kind,key,bytes);}catch(IOException failure){throw new UncheckedIOException(failure);}
                assertThat(db.update("INSERT INTO "+SV+" VALUES (?,?,?,?,?)",name,next,key,bytes.length,byteDigest(bytes))).isEqualTo(1);
                assertThat(db.update("UPDATE "+SC+" SET generation=? WHERE kind=? AND generation=?",next,name,expected)).isEqualTo(1);
            }
            assertThat(db.update("INSERT INTO "+SP+" VALUES (?,?,?,?)",operation,expected,next,byteDigest(bytes))).isEqualTo(1);
            beforeCommit.run();
            return next;
        });
    }
    void pairVisibility(long generation,long versions,long receipts){
        assertThat(db.queryForList("SELECT generation FROM "+SC+" ORDER BY kind",Long.class)).containsExactly(generation,generation);
        assertThat(db.queryForObject("SELECT count(*) FROM "+SV,Long.class)).isEqualTo(versions);
        assertThat(db.queryForObject("SELECT count(*) FROM "+SP,Long.class)).isEqualTo(receipts);
    }
    @Test void concurrentPairPublicationRollbackAndLostAcknowledgement()throws Exception{
        startFence();
        db.execute("""
            CREATE TABLE app.mrr_test_storage_current(kind text PRIMARY KEY,generation bigint NOT NULL CHECK(generation>=0));
            CREATE TABLE app.mrr_test_storage_version(kind text NOT NULL,generation bigint NOT NULL CHECK(generation>0),
              object_key text NOT NULL UNIQUE,bytes integer NOT NULL,digest text NOT NULL,PRIMARY KEY(kind,generation));
            CREATE TABLE app.mrr_test_storage_binding(credential uuid PRIMARY KEY,kind text NOT NULL,generation bigint NOT NULL,
              FOREIGN KEY(kind,generation) REFERENCES app.mrr_test_storage_version(kind,generation));
            CREATE TABLE app.mrr_test_storage_publication(operation uuid PRIMARY KEY,expected bigint NOT NULL,
              generation bigint NOT NULL UNIQUE,digest text NOT NULL);
            INSERT INTO app.mrr_test_storage_current VALUES ('NAS',0),('OSS',0);
            """);
        byte[] original=new byte[256*1024];new Random(20261212L).nextBytes(original);
        byte[] revised=original.clone();revised[0]^=1;
        var nas=com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.NAS;
        var oss=com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.OSS;
        var pool=java.util.concurrent.Executors.newFixedThreadPool(8);
        try(var store=new com.weepwood.imgapi.storage.ArchiveVersionedStorageMock(root)){
            assertThat(publishPair(store,0,UUID.randomUUID(),original,false,()->{})).isEqualTo(1L);
            UUID oldNas=bindStorage("NAS"),oldOss=bindStorage("OSS");
            var ready=new java.util.concurrent.CountDownLatch(8);
            var go=new java.util.concurrent.CountDownLatch(1);
            var futures=new ArrayList<java.util.concurrent.Future<Boolean>>();
            for(int i=0;i<8;i++)futures.add(pool.submit(()->{
                ready.countDown();raceWait(go);
                try{
                    assertThat(publishPair(store,1,UUID.randomUUID(),revised,false,()->{})).isEqualTo(2L);
                    return true;
                }catch(BusinessException stale){assertThat(stale.getCode()).isEqualTo(401);return false;}
            }));
            try{raceWait(ready);}finally{go.countDown();}
            int winners=0;
            for(var f:futures)if(f.get(15,java.util.concurrent.TimeUnit.SECONDS))winners++;
            assertThat(winners).isEqualTo(1);
            pairVisibility(2,4,2);
            assertThat(store.objectCount(nas)).isEqualTo(2);assertThat(store.objectCount(oss)).isEqualTo(2);
            rejectStorage(store,nas,oldNas);rejectStorage(store,oss,oldOss);
            UUID secondNas=bindStorage("NAS"),secondOss=bindStorage("OSS");
            UUID failed=UUID.randomUUID();
            assertThatThrownBy(()->publishPair(store,2,failed,original,true,()->{}))
                .isInstanceOf(UncheckedIOException.class).hasCauseInstanceOf(FileAlreadyExistsException.class);
            pairVisibility(2,4,2);
            assertThat(store.objectCount(nas)).isEqualTo(3);assertThat(store.objectCount(oss)).isEqualTo(2);
            var staged=new java.util.concurrent.CountDownLatch(1);
            var abort=new java.util.concurrent.CountDownLatch(1);
            UUID aborted=UUID.randomUUID();
            var pending=pool.submit(()->publishPair(store,2,aborted,original,false,()->{
                staged.countDown();raceWait(abort);throw new IllegalStateException("synthetic precommit failure");
            }));
            try{
                raceWait(staged);
                pairVisibility(2,4,2); // Independent connection cannot see either uncommitted pointer/receipt.
            }finally{abort.countDown();}
            assertThatThrownBy(()->pending.get(15,java.util.concurrent.TimeUnit.SECONDS))
                .isInstanceOf(java.util.concurrent.ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
            pairVisibility(2,4,2);
            for(var kind:List.of(nas,oss)){
                try(var in=openStorage(store,kind,kind==nas?secondNas:secondOss)){
                    assertThat(byteDigest(in.readAllBytes())).isEqualTo(byteDigest(revised));
                }
            }
            store.assertIdle();
            UUID unknown=UUID.randomUUID();
            assertThatThrownBy(()->{
                assertThat(publishPair(store,2,unknown,original,false,()->{})).isEqualTo(3L);
                throw new IOException("synthetic lost client acknowledgement");
            }).isInstanceOf(IOException.class);
            pairVisibility(3,6,3);
            assertThat(publishPair(store,2,unknown,original,false,()->{throw new AssertionError("replay staged");})).isEqualTo(3L);
            reject(()->publishPair(store,2,unknown,revised,false,()->{}));
            pairVisibility(3,6,3);
            rejectStorage(store,nas,secondNas);rejectStorage(store,oss,secondOss);
            for(var kind:List.of(nas,oss)){
                String name=kind.name();
                assertThat(db.queryForList("SELECT generation FROM "+SV+" WHERE kind=? ORDER BY generation",Long.class,name)).containsExactly(1L,2L,3L);
                assertThat(storedVersion(name,1).digest()).isEqualTo(storedVersion(name,3).digest());
                assertThat(storedVersion(name,1).key()).isNotEqualTo(storedVersion(name,3).key());
                for(long gen=1;gen<=3;gen++){
                    var version=storedVersion(name,gen);
                    try(var in=store.open(kind,version.key())){
                        byte[] actual=in.readAllBytes();
                        assertThat(actual.length).isEqualTo(version.bytes());
                        assertThat(byteDigest(actual)).isEqualTo(version.digest());
                    }
                }
                try(var in=openStorage(store,kind,bindStorage(name))){
                    assertThat(byteDigest(in.readAllBytes())).isEqualTo(byteDigest(original));
                }
                store.assertIdle();
            }
            assertThat(store.objectCount(nas)).isEqualTo(5);assertThat(store.objectCount(oss)).isEqualTo(4);
            assertThat(db.queryForObject("SELECT count(*) FROM "+R,Long.class)).isEqualTo(8L);
            System.out.printf("LD02 STORAGE_PAIR writers=8 winners=%d stale=7 committed_pairs=3 second_put_rollback=1 precommit_rollback=1 invisible=1 lost_ack=1 replay=1 mismatch_reject=1 verified_versions=6 stale_credentials=4 audit_events=8 nas_objects=5 oss_objects=4 unreferenced=3 digest=%s%n",winners,byteDigest(original));
        }finally{
            pool.shutdownNow();
            assertThat(pool.awaitTermination(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            db.execute("DROP TABLE "+SB+","+SV+","+SC+","+SP);
        }
    }
    static final String GC="app.mrr_test_storage_gc_seen", GP="app.mrr_test_storage_gc_pin", GA="app.mrr_test_storage_gc_audit";
    static final long GC_GRACE=86400; // Synthetic observation clock, not production retention policy.
    record GcObject(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind kind,String key){}
    void gcLock(GcObject o){
        db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=? FOR UPDATE",Long.class,o.kind().name());
    }
    boolean gcReferenced(GcObject o){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM "+SV+
            " WHERE kind=? AND object_key=? UNION ALL SELECT 1 FROM "+GP+" WHERE kind=? AND object_key=?)",
            Boolean.class,o.kind().name(),o.key(),o.kind().name(),o.key()));
    }
    void gcPin(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,GcObject o){
        tx.executeWithoutResult(t->{
            gcLock(o);
            if(gcEvent(o,"INTENT")!=0)throw denied();
            try{if(!store.ownedUnchanged(o.kind(),o.key()))throw denied();}
            catch(IOException e){throw new UncheckedIOException(e);}
            db.update("INSERT INTO "+GP+" VALUES (?,?)",o.kind().name(),o.key());
            db.update("DELETE FROM "+GC+" WHERE kind=? AND object_key=?",o.kind().name(),o.key());
        });
    }
    List<GcObject> gcScan(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,long now){
        return tx.execute(t->{
            var found=new ArrayList<GcObject>();
            for(var kind:com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.values()){
                db.queryForObject("SELECT generation FROM "+SC+" WHERE kind=? FOR UPDATE",Long.class,kind.name());
                try{
                    for(String key:store.inventory(kind)){
                        var o=new GcObject(kind,key);
                        if(!store.ownedUnchanged(kind,key)||gcReferenced(o)){
                            db.update("DELETE FROM "+GC+" WHERE kind=? AND object_key=?",kind.name(),key);
                            continue;
                        }
                        db.update("INSERT INTO "+GC+" VALUES (?,?,?) ON CONFLICT DO NOTHING",kind.name(),key,now);
                        found.add(o);
                    }
                }catch(IOException failure){throw new UncheckedIOException(failure);}
            }
            return List.copyOf(found);
        });
    }
    long gcEvent(GcObject o,String phase){
        return db.queryForObject("SELECT count(*) FROM "+GA+" WHERE kind=? AND object_key=? AND phase=?",
            Long.class,o.kind().name(),o.key(),phase);
    }
    List<GcObject> gcPending(){
        return db.query("SELECT i.kind,i.object_key FROM "+GA+" i WHERE i.phase='INTENT' AND NOT EXISTS(SELECT 1 FROM "+GA+
            " o WHERE o.kind=i.kind AND o.object_key=i.object_key AND o.phase='OUTCOME') ORDER BY i.kind,i.object_key",
            (r,n)->new GcObject(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.valueOf(r.getString(1)),r.getString(2)));
    }
    void gcAudit(GcObject o,String phase,String result){
        assertThat(db.update("INSERT INTO "+GA+" VALUES (?,?,?,?)",o.kind().name(),o.key(),phase,result)).isEqualTo(1);
    }
    String gcSweep(com.weepwood.imgapi.storage.ArchiveVersionedStorageMock store,GcObject o,long now,
        boolean failIntent,boolean failOutcome){
        return tx.execute(t->{
            gcLock(o); // Shared with publisher, reader admission and pin registration.
            if(gcEvent(o,"OUTCOME")!=0)return "DONE";
            if(gcReferenced(o))return "REFERENCED";
            var seen=db.queryForList("SELECT first_seen FROM "+GC+" WHERE kind=? AND object_key=?",
                Long.class,o.kind().name(),o.key());
            if(seen.isEmpty())return "UNOBSERVED";
            if(now<seen.getFirst()||now-seen.getFirst()<GC_GRACE)return "GRACE";
            try{
                boolean intent=gcEvent(o,"INTENT")!=0;
                if(intent&&store.missing(o.kind(),o.key())){
                    gcAudit(o,"OUTCOME","ABSENT_AFTER_INTENT");
                    return "RECONCILED"; // Do not claim we know which actor removed it.
                }
                if(!store.ownedUnchanged(o.kind(),o.key()))return "IDENTITY_CHANGED";
                if(!intent)tx.executeWithoutResult(inner->{
                    gcAudit(o,"INTENT","ATTEMPT");
                    if(failIntent)throw new IllegalStateException("synthetic intent rollback");
                });
                if(!store.deleteOwned(o.kind(),o.key()))throw new IllegalStateException("object identity changed");
                gcAudit(o,"OUTCOME","DELETED");
                if(failOutcome)throw new IllegalStateException("synthetic outcome rollback");
                return "DELETED";
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        });
    }
    @Test void orphanCollectionGraceReferenceRecheckAndDurableAudit()throws Exception{
        startFence();
        db.execute("""
            CREATE TABLE app.mrr_test_storage_current(kind text PRIMARY KEY,generation bigint NOT NULL CHECK(generation>=0));
            CREATE TABLE app.mrr_test_storage_version(kind text NOT NULL,generation bigint NOT NULL CHECK(generation>0),
              object_key text NOT NULL UNIQUE,bytes integer NOT NULL,digest text NOT NULL,PRIMARY KEY(kind,generation));
            CREATE TABLE app.mrr_test_storage_binding(credential uuid PRIMARY KEY,kind text NOT NULL,generation bigint NOT NULL,
              FOREIGN KEY(kind,generation) REFERENCES app.mrr_test_storage_version(kind,generation));
            CREATE TABLE app.mrr_test_storage_publication(operation uuid PRIMARY KEY,expected bigint NOT NULL,
              generation bigint NOT NULL UNIQUE,digest text NOT NULL);
            CREATE TABLE app.mrr_test_storage_gc_seen(kind text NOT NULL,object_key text NOT NULL,first_seen bigint NOT NULL,
              PRIMARY KEY(kind,object_key));
            CREATE TABLE app.mrr_test_storage_gc_pin(kind text NOT NULL,object_key text NOT NULL,PRIMARY KEY(kind,object_key));
            CREATE TABLE app.mrr_test_storage_gc_audit(kind text NOT NULL,object_key text NOT NULL,phase text NOT NULL,result text NOT NULL,
              PRIMARY KEY(kind,object_key,phase),
              CHECK((phase='INTENT' AND result='ATTEMPT') OR (phase='OUTCOME' AND result IN ('DELETED','ABSENT_AFTER_INTENT'))));
            INSERT INTO app.mrr_test_storage_current VALUES ('NAS',0),('OSS',0);
            """);
        var nas=com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.NAS;
        var oss=com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.OSS;
        byte[] original=new byte[64*1024];new Random(20261212L).nextBytes(original);
        byte[] revised=original.clone();revised[0]^=1;
        long now=1000000L, mature=now+GC_GRACE;
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try(var store=new com.weepwood.imgapi.storage.ArchiveVersionedStorageMock(root)){
            publishPair(store,0,UUID.randomUUID(),original,false,()->{});
            UUID oldNas=bindStorage("NAS"),oldOss=bindStorage("OSS");
            publishPair(store,1,UUID.randomUUID(),revised,false,()->{});
            UUID currentNas=bindStorage("NAS"),currentOss=bindStorage("OSS");
            assertThatThrownBy(()->publishPair(store,2,UUID.randomUUID(),original,true,()->{}))
                .isInstanceOf(UncheckedIOException.class).hasCauseInstanceOf(FileAlreadyExistsException.class);
            assertThatThrownBy(()->publishPair(store,2,UUID.randomUUID(),original,false,()->{throw new IllegalStateException("rollback");}))
                .isInstanceOf(IllegalStateException.class);
            pairVisibility(2,4,2);
            var orphans=gcScan(store,now);
            assertThat(orphans).hasSize(3);
            assertThat(orphans.stream().filter(o->o.kind()==nas).count()).isEqualTo(2);
            assertThat(orphans.stream().filter(o->o.kind()==oss).count()).isEqualTo(1);
            var pending=new GcObject(nas,"v3-"+UUID.randomUUID());
            var late=new GcObject(oss,"v3-"+UUID.randomUUID());
            var changed=new GcObject(nas,"v3-"+UUID.randomUUID());
            var unknown=new GcObject(oss,"v3-"+UUID.randomUUID());
            var young=new GcObject(nas,"v3-"+UUID.randomUUID());
            for(var o:List.of(pending,late,changed))store.put(o.kind(),o.key(),original);
            gcPin(store,pending);
            Files.write(root.resolve("oss-mock").resolve(unknown.key()),original,StandardOpenOption.CREATE_NEW);
            assertThat(gcScan(store,now)).containsExactlyInAnyOrderElementsOf(
                java.util.stream.Stream.concat(orphans.stream(),java.util.stream.Stream.of(late,changed)).toList());
            for(var o:orphans)assertThat(gcSweep(store,o,mature-1,false,false)).isEqualTo("GRACE");
            assertThat(gcSweep(store,orphans.getFirst(),now-1,false,false)).isEqualTo("GRACE");
            gcPin(store,late); // New reference after scan, before sweep.
            Files.write(root.resolve("nas-mock").resolve(changed.key()),revised,StandardOpenOption.TRUNCATE_EXISTING);
            assertThat(gcSweep(store,late,mature,false,false)).isEqualTo("REFERENCED");
            assertThat(gcSweep(store,pending,mature,false,false)).isEqualTo("REFERENCED");
            assertThat(gcSweep(store,changed,mature,false,false)).isEqualTo("IDENTITY_CHANGED");
            assertThat(gcSweep(store,unknown,mature,false,false)).isEqualTo("UNOBSERVED");
            store.put(young.kind(),young.key(),original);
            assertThat(gcScan(store,mature)).contains(young).doesNotContain(late,pending,changed,unknown);
            assertThat(gcSweep(store,young,mature,false,false)).isEqualTo("GRACE");
            for(var kind:List.of(nas,oss))for(long gen=1;gen<=2;gen++){
                var version=storedVersion(kind.name(),gen);
                assertThat(gcSweep(store,new GcObject(kind,version.key()),mature,false,false)).isEqualTo("REFERENCED");
            }
            var first=orphans.getFirst();
            // Actual unavailable reference relation: both discovery and deletion must fail closed.
            db.execute("ALTER TABLE "+GP+" RENAME TO mrr_test_storage_gc_pin_unavailable");
            try{
                assertThatThrownBy(()->gcScan(store,mature)).isInstanceOf(org.springframework.dao.DataAccessException.class);
                assertThatThrownBy(()->gcSweep(store,first,mature,false,false)).isInstanceOf(org.springframework.dao.DataAccessException.class);
                assertThat(store.ownedUnchanged(first.kind(),first.key())).isTrue();
                assertThat(gcEvent(first,"INTENT")).isZero();
            }finally{db.execute("ALTER TABLE app.mrr_test_storage_gc_pin_unavailable RENAME TO mrr_test_storage_gc_pin");}
            assertThatThrownBy(()->gcSweep(store,first,mature,true,false)).isInstanceOf(IllegalStateException.class);
            assertThat(gcEvent(first,"INTENT")).isZero();
            assertThat(store.ownedUnchanged(first.kind(),first.key())).isTrue();
            var ready=new java.util.concurrent.CountDownLatch(2);
            var go=new java.util.concurrent.CountDownLatch(1);
            var workers=new ArrayList<java.util.concurrent.Future<String>>();
            for(int i=0;i<2;i++)workers.add(pool.submit(()->{ready.countDown();raceWait(go);return gcSweep(store,first,mature,false,false);}));
            try{raceWait(ready);}finally{go.countDown();}
            var outcomes=new ArrayList<String>();
            for(var worker:workers)outcomes.add(worker.get(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThat(outcomes).containsExactlyInAnyOrder("DELETED","DONE");
            var second=orphans.get(1);
            assertThatThrownBy(()->gcSweep(store,second,mature,false,true)).isInstanceOf(IllegalStateException.class);
            assertThat(store.missing(second.kind(),second.key())).isTrue();
            assertThat(gcEvent(second,"INTENT")).isEqualTo(1);
            assertThat(gcEvent(second,"OUTCOME")).isZero();
            reject(()->gcPin(store,second));
            assertThat(gcPending()).containsExactly(second);
            assertThat(gcSweep(store,gcPending().getFirst(),mature,false,false)).isEqualTo("RECONCILED");
            assertThat(gcPending()).isEmpty();
            assertThat(gcSweep(store,second,mature,false,false)).isEqualTo("DONE");
            assertThat(gcSweep(store,orphans.get(2),mature,false,false)).isEqualTo("DELETED");
            for(var o:orphans){
                assertThat(store.missing(o.kind(),o.key())).isTrue();
                assertThatThrownBy(()->store.put(o.kind(),o.key(),original)).isInstanceOf(FileAlreadyExistsException.class);
                assertThat(gcEvent(o,"INTENT")).isEqualTo(1);
                assertThat(gcEvent(o,"OUTCOME")).isEqualTo(1);
            }
            assertThat(db.queryForObject("SELECT count(*) FROM "+GA,Long.class)).isEqualTo(6);
            assertThat(db.queryForList("SELECT result FROM "+GA+" WHERE phase='OUTCOME' ORDER BY result",String.class))
                .containsExactly("ABSENT_AFTER_INTENT","DELETED","DELETED");
            pairVisibility(2,4,2);
            rejectStorage(store,nas,oldNas);rejectStorage(store,oss,oldOss);
            for(var kind:List.of(nas,oss)){
                for(long gen=1;gen<=2;gen++){
                    var v=storedVersion(kind.name(),gen);
                    try(var in=store.open(kind,v.key())){assertThat(byteDigest(in.readAllBytes())).isEqualTo(v.digest());}
                }
                try(var in=openStorage(store,kind,kind==nas?currentNas:currentOss)){
                    assertThat(byteDigest(in.readAllBytes())).isEqualTo(byteDigest(revised));
                }
                store.assertIdle();
            }
            assertThat(store.objectCount(nas)+store.objectCount(oss)).isEqualTo(9);
            for(var o:List.of(pending,late,changed,unknown,young))
                assertThat(store.missing(o.kind(),o.key())).isFalse();
            System.out.printf("LD02 STORAGE_GC scanned=12 rollback_orphans=3 deleted=3 retained=9 version_refs=4 pin_refs=2 late_ref=1 unknown=1 changed=1 grace_reject=5 concurrent_collectors=2 duplicate_noop=1 intent_rollback=1 outcome_rollback=1 reconciled=1 reference_unavailable_reject=2 pending_audit=0 key_reuse_reject=3 gc_audit_events=6 versions_verified=4 current_reads=2%n");
        }finally{
            pool.shutdownNow();assertThat(pool.awaitTermination(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            db.execute("DROP TABLE "+GA+","+GP+","+GC+","+SB+","+SV+","+SC+","+SP);
        }
    }
    @Test void nasOssMockMonotonicGenerationAndInterruptedRecovery()throws Exception{
        startFence();
        db.execute("""
            CREATE TABLE app.mrr_test_storage_current(kind text PRIMARY KEY,generation bigint NOT NULL CHECK(generation>=0));
            CREATE TABLE app.mrr_test_storage_version(kind text NOT NULL,generation bigint NOT NULL CHECK(generation>0),
              object_key text NOT NULL UNIQUE,bytes integer NOT NULL,digest text NOT NULL,PRIMARY KEY(kind,generation));
            CREATE TABLE app.mrr_test_storage_binding(credential uuid PRIMARY KEY,kind text NOT NULL,generation bigint NOT NULL,
              FOREIGN KEY(kind,generation) REFERENCES app.mrr_test_storage_version(kind,generation));
            INSERT INTO app.mrr_test_storage_current VALUES ('NAS',0),('OSS',0);
            """);
        byte[] original=new byte[2*1024*1024];new Random(20261212L).nextBytes(original);
        byte[] revised=original.clone();revised[original.length-1]^=1;
        try(var store=new com.weepwood.imgapi.storage.ArchiveVersionedStorageMock(root)){
            for(var kind:com.weepwood.imgapi.storage.ArchiveVersionedStorageMock.Kind.values()){
                String name=kind.name();
                var first=publishStorage(store,kind,0,original);UUID old=bindStorage(name);
                assertThat(first.generation()).isEqualTo(1);
                assertThatThrownBy(()->store.put(kind,first.key(),revised)).isInstanceOf(FileAlreadyExistsException.class);
                // Interrupted source is retried using the same exact version key, never a mutable latest alias.
                byte[] prefix=interruptedStorage(store,kind,old);
                assertThat(prefix).isEqualTo(Arrays.copyOf(original,prefix.length));
                try(var retry=openStorage(store,kind,old)){
                    assertThat(retry.readNBytes(prefix.length)).isEqualTo(prefix);
                    var staged=new ByteArrayOutputStream();staged.write(prefix);retry.transferTo(staged);
                    assertThat(staged.size()).isEqualTo(first.bytes());
                    assertThat(byteDigest(staged.toByteArray())).isEqualTo(first.digest());
                }
                store.assertIdle();
                var second=publishStorage(store,kind,1,revised);UUID middle=bindStorage(name);
                rejectStorage(store,kind,old);
                reject(()->publishStorage(store,kind,1,original)); // stale CAS never moves the pointer
                assertThat(currentStorage(name)).isEqualTo(2);
                assertThat(interruptedStorage(store,kind,middle)).isEqualTo(Arrays.copyOf(revised,prefix.length));
                // Original bytes restored as a new generation, so an old credential cannot revive on ABA.
                StorageVersion third;
                // Already-admitted handles remain pinned to their immutable object, not the new pointer.
                try(var pinned=openStorage(store,kind,middle)){
                    third=publishStorage(store,kind,2,original);
                    assertThat(byteDigest(pinned.readAllBytes())).isEqualTo(second.digest());
                    assertThat(second.digest()).isNotEqualTo(third.digest());
                }
                store.assertIdle();
                UUID latest=bindStorage(name);
                assertThat(third.digest()).isEqualTo(first.digest());assertThat(third.key()).isNotEqualTo(first.key());
                assertThat(third.generation()).isEqualTo(3);
                rejectStorage(store,kind,middle);rejectStorage(store,kind,old);
                // Old immutable objects are retained but cannot be reached through a stale binding.
                try(var fresh=openStorage(store,kind,latest)){
                    assertThat(byteDigest(fresh.readAllBytes())).isEqualTo(third.digest());
                }
                store.assertIdle();
                assertThat(db.queryForList("SELECT generation FROM "+SV+" WHERE kind=? ORDER BY generation",Long.class,name)).containsExactly(1L,2L,3L);
                assertThat(store.cuts(kind)).isEqualTo(2);assertThat(store.opens(kind)).isEqualTo(5);
                assertThat(store.objectCount(kind)).isEqualTo(3);
                System.out.printf("LD02 STORAGE_MOCK kind=%s bytes=%d generations=3 aba_reject=1 stale_reject=3 stale_cas=1 overwrite_reject=1 cuts=%d same_version_resume=1 changed_version_resume_reject=1 pinned_read=1 fresh_read=1 objects=3 upstream_opens=%d digest=%s%n",
                    name,original.length,store.cuts(kind),store.opens(kind),first.digest());
            }
            assertThat(db.queryForObject("SELECT count(*) FROM "+R,Long.class)).isEqualTo(12);
            assertThat(db.queryForObject("SELECT count(*) FROM "+SV,Long.class)).isEqualTo(6);
            assertThat(db.queryForObject("SELECT count(*) FROM "+SB,Long.class)).isEqualTo(6);
            store.assertIdle();
        }finally{db.execute("DROP TABLE "+SB+","+SV+","+SC);}
    }
    @Test void checkedFileReplacementRejectsBeforeDisclosureAndSnapshotCannotChange()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));
        byte[] original={37,5,7},replacement={99,5,7};
        localize(scan,"atomic.png",original);Path file=root.resolve("atomic.png");
        String session=exchange(issueTicket(a),scan);
        String trace="synthetic-atomic-reject-"+UUID.randomUUID();workerTrace(trace);
        var checked=new java.util.concurrent.CountDownLatch(1);
        var changed=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            var pending=pool.submit(()->{
                workerTrace(trace);
                try{reject(()->open(session,scan,true,()->{checked.countDown();raceWait(changed);}));}
                finally{RequestContextHolder.resetRequestAttributes();}
            });
            raceWait(checked);Files.write(file,replacement);changed.countDown();
            pending.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(openCount(a)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_access_log WHERE client_id=? AND request_id=? AND action='IMAGE'",Long.class,client,trace)).isZero();
            Files.write(file,original);
            String success="synthetic-atomic-read-"+UUID.randomUUID();workerTrace(success);
            try(var admitted=open(session,scan,true,()->{})){
                assertThat(openCount(a)).isEqualTo(1);
                Files.write(file,replacement);
                assertThat(admitted.readAll()).containsExactly(original);
            }
            imagePair(success,"SUCCESS");
            assertThat(openCount(a)).isZero();reject(()->open(session,scan,true,()->{}));
            // A failing snapshot binding must not consume the ticket or create a session.
            Files.write(file,new byte[65537]);String ticket=issueTicket(a);
            long sessions=db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client);
            assertThatThrownBy(()->exchange(ticket,scan)).isInstanceOf(java.io.UncheckedIOException.class);
            assertThat(ticketUnused(ticket)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",Long.class,client)).isEqualTo(sessions);
            assertThat(db.queryForObject("SELECT count(*) FROM "+I,Long.class)).isEqualTo(1);
            System.out.println("LD02 ATOMIC_SNAPSHOT checked_replacement_reject=1 post_admission_immutable=1 stale_retry_reject=1 binding_rollback=1 success_pairs=1 open=0");
        }finally{changed.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}
    }
    @Test void concurrentAdmissionAndMergeBothOrdersFailClosed()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));localize(scan,"race.png",new byte[]{3,5,7});
        String session=exchange(issueTicket(a),scan);
        String trace="synthetic-atomic-race-"+UUID.randomUUID();
        var checked=new java.util.concurrent.CountDownLatch(1);
        var releaseCheck=new java.util.concurrent.CountDownLatch(1);
        var admitted=new java.util.concurrent.CountDownLatch(1);
        var releaseRead=new java.util.concurrent.CountDownLatch(1);
        var mergeLocked=new java.util.concurrent.CountDownLatch(1);
        var releaseMerge=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            var reading=pool.submit(()->{
                workerTrace(trace);
                try(var handle=open(session,scan,true,()->{checked.countDown();raceWait(releaseCheck);})){
                    admitted.countDown();raceWait(releaseRead);return handle.readAll();
                }finally{RequestContextHolder.resetRequestAttributes();}
            });
            raceWait(checked);
            // Independent transaction competes while the reader has validated but not opened.
            lockRejected(()->drain(a,b));assertThat(draining(a)||draining(b)).isFalse();
            releaseCheck.countDown();raceWait(admitted);
            assertThat(openCount(a)).isEqualTo(1);drain(a,b);
            MasterPlan blocked=merge();readyMaster(blocked);
            assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");masterPaired(blocked,"ROLLED_BACK");
            releaseRead.countDown();assertThat(reading.get(10,java.util.concurrent.TimeUnit.SECONDS)).containsExactly((byte)3,(byte)5,(byte)7);
            imagePair(trace,"SUCCESS");assertThat(openCount(a)).isZero();
            MasterPlan retry=merge();readyMaster(retry);
            var merging=pool.submit(()->{
                as(approver);
                try{return mutate(retry,false,()->{mergeLocked.countDown();raceWait(releaseMerge);});}
                finally{com.weepwood.imgapi.utils.AuthContext.clear();}
            });
            raceWait(mergeLocked);
            lockRejected(()->open(session,scan,true,()->{}));
            releaseMerge.countDown();assertThat(merging.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(b);
            masterPaired(retry,"COMMITTED");reopenAfterCommit(b);
            reject(()->open(session,scan,true,()->{}));
            String fresh=exchange(issueTicket(b),scan);String newTrace="synthetic-atomic-fresh-"+UUID.randomUUID();workerTrace(newTrace);
            try(var handle=open(fresh,scan,true,()->{})){assertThat(handle.readAll()).containsExactly((byte)3,(byte)5,(byte)7);}
            imagePair(newTrace,"SUCCESS");assertThat(openCount(a)+openCount(b)).isZero();
            System.out.println("LD02 ATOMIC_RACE lock_reject=2 in_flight_rollback=1 merge_commit=1 old_session_reject=1 fresh_read=1 image_pairs=2 master_pairs=2 open=0");
        }finally{
            releaseCheck.countDown();releaseRead.countDown();releaseMerge.countDown();pool.shutdownNow();
            assertThat(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }
    @Test void independentWorkerHoldsActualImageUntilDrainCompletes()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));localize(scan,"worker.png",new byte[]{3,5,7});
        String session=exchange(issueTicket(a));
        var admitted=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        var work=pool.submit(()->{
            var req=new MockHttpServletRequest();req.setAttribute("requestId","synthetic-worker-"+UUID.randomUUID());
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
            try(var stream=open(session,scan)){
                admitted.countDown();
                if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");
                return stream.readAll();
            }finally{RequestContextHolder.resetRequestAttributes();}
        });
        try{
            assertThat(admitted.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            drain(a,b);reject(()->open(session,scan));
            MasterPlan p=merge();readyMaster(p);
            assertThatThrownBy(()->mutate(p,false)).hasMessage("IN_FLIGHT");masterPaired(p,"ROLLED_BACK");
            assertThat(openCount(a)).isEqualTo(1L);
            release.countDown();assertThat(work.get(10,java.util.concurrent.TimeUnit.SECONDS)).containsExactly((byte)3,(byte)5,(byte)7);
            assertThat(openCount(a)).isZero();
            MasterPlan retry=merge();readyMaster(retry);mutate(retry,false);masterPaired(retry,"COMMITTED");reopenAfterCommit(b);
            reject(()->open(session,scan));
            System.out.println("LD02 REAL_WORKER separate_thread=1 drain_reject=1 mutation_block=1 closed=1 retry_commit=1");
        }finally{release.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}
    }
    record DrainChild(Process process,UUID lease,String owner,Path log){}
    DrainChild launchDrainChild(Path file,long master)throws Exception{
        return launchDrainChild(file,master,null,null);
    }
    DrainChild launchDrainChild(Path file,long master,Path control,String url)throws Exception{
        UUID lease=UUID.randomUUID();String owner="synthetic-process-"+UUID.randomUUID();
        Path log=Files.createTempFile(root,"drain-worker-",".log");
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xmx96m","-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
            ArchiveDrainWorker.class.getName(),lease.toString(),Long.toString(master),Long.toString(generation(master)),
            scopeHash(master),owner,file.toString());
        builder.environment().put("MRR_DRAIN_LAB",db.queryForObject("SHOW data_directory",String.class));
        if(url!=null)builder.environment().put("MRR_TEST_POSTGRES_URL",url);
        if(control!=null)builder.command().add(control.toString());
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        return new DrainChild(builder.start(),lease,owner,log);
    }
    void awaitDrainChild(DrainChild c,String marker)throws Exception{
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline){
            String log=Files.readString(c.log());
            if(log.contains(marker))return;
            if(!c.process().isAlive())throw new AssertionError(log);
            Thread.sleep(25);
        }
        throw new AssertionError("Worker deadline: "+Files.readString(c.log()));
    }
    void childExit(DrainChild c,int code)throws Exception{
        assertThat(c.process().waitFor(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(c.process().exitValue()).as(Files.readString(c.log())).isEqualTo(code);
    }
    void signalDrainChild(DrainChild c,int command)throws IOException{
        c.process().getOutputStream().write(command);c.process().getOutputStream().flush();
    }
    String childState(DrainChild c){
        return db.queryForObject("SELECT state FROM "+T+" WHERE id=? AND artifact=?",String.class,c.lease(),c.owner());
    }
    int recoverExitedChild(DrainChild c){
        // The originating supervisor owns the exact Process object, not a reusable PID or timeout.
        if(c.process().isAlive())throw new IllegalStateException("OWNER_NOT_CONFIRMED_EXITED");
        return tx.execute(t->{
            locks();
            return db.update("UPDATE "+T+" SET state='CANCELLED' WHERE id=? AND artifact=? AND state='OPEN'",
                c.lease(),c.owner());
        });
    }
    @Test void separateJvmDrainCrashAndAcknowledgementReconciliation()throws Exception{
        startFence();
        Path file=root.resolve("synthetic-drain.bin");Files.write(file,new byte[]{37,5,7});
        String session=exchange(issueTicket(a));
        int scan=Math.toIntExact(ids.get(Family.SCAN));
        var children=new ArrayList<DrainChild>();
        try{
            var normal=launchDrainChild(file,a);children.add(normal);awaitDrainChild(normal,"OPEN ");
            var crash=launchDrainChild(file,b);children.add(crash);awaitDrainChild(crash,"OPEN ");
            var ack=launchDrainChild(file,a);children.add(ack);awaitDrainChild(ack,"OPEN ");
            assertThat(children.stream().map(c->c.process().pid()).distinct().count()).isEqualTo(3);
            assertThat(openCount(a)).isEqualTo(2);assertThat(openCount(b)).isEqualTo(1);
            drain(a,b);reject(()->open(session,scan));
            var denied=launchDrainChild(file,a);children.add(denied);childExit(denied,0);
            assertThat(Files.readString(denied.log())).contains("DENIED");
            assertThat(db.queryForObject("SELECT count(*) FROM "+T+" WHERE id=?",Long.class,denied.lease())).isZero();
            assertThatThrownBy(()->recoverExitedChild(crash)).hasMessage("OWNER_NOT_CONFIRMED_EXITED");
            MasterPlan blocked=merge();readyMaster(blocked);
            assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");masterPaired(blocked,"ROLLED_BACK");
            signalDrainChild(normal,'c');childExit(normal,0);assertThat(childState(normal)).isEqualTo("DONE");
            signalDrainChild(ack,'a');childExit(ack,42);assertThat(childState(ack)).isEqualTo("DONE");
            assertThat(recoverExitedChild(ack)).isZero();
            assertThat(openCount(a)).isZero();assertThat(openCount(b)).isEqualTo(1);
            MasterPlan stillBlocked=merge();readyMaster(stillBlocked);
            assertThatThrownBy(()->mutate(stillBlocked,false)).hasMessage("IN_FLIGHT");masterPaired(stillBlocked,"ROLLED_BACK");
            crash.process().destroyForcibly();assertThat(crash.process().waitFor(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(crash.process().exitValue()).isNotZero();
            assertThat(childState(crash)).isEqualTo("OPEN");
            MasterPlan orphan=merge();readyMaster(orphan);
            assertThatThrownBy(()->mutate(orphan,false)).hasMessage("IN_FLIGHT");masterPaired(orphan,"ROLLED_BACK");
            assertThat(recoverExitedChild(crash)).isEqualTo(1);assertThat(recoverExitedChild(crash)).isZero();
            assertThat(childState(crash)).isEqualTo("CANCELLED");assertThat(openCount(b)).isZero();
            MasterPlan retry=merge();readyMaster(retry);mutate(retry,false);masterPaired(retry,"COMMITTED");
            reopenAfterCommit(b);reject(()->sessionCheck(session));
            assertThat(db.queryForList("SELECT state FROM "+T+" WHERE artifact LIKE 'synthetic-process-%' ORDER BY state",String.class))
                .containsExactly("CANCELLED","DONE","DONE");
            System.out.println("LD02 MULTI_JVM workers=4 admitted=3 denied=1 live_recovery_reject=1 mutation_block=3 normal_close=1 ack_loss=1 forced_exit=1 recovered=1 idempotent=2 retry_commit=1 open=0");
        }finally{
            for(var c:children)if(c.process().isAlive()){
                c.process().destroyForcibly();
                assertThat(c.process().waitFor(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            }
        }
    }
    void mark(Path control,String name)throws IOException{
        Path temporary=Files.createTempFile(control,"marker-",".tmp");
        Files.writeString(temporary,"c");
        Files.move(temporary,control.resolve(name),StandardCopyOption.ATOMIC_MOVE);
    }
    void assertDrainBlocked(String evidence)throws Exception{
        MasterPlan blocked=merge();readyMaster(blocked);
        assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");
        masterPaired(blocked,"ROLLED_BACK");
        assertThat(masterEvidence()).isEqualTo(evidence);
    }
    void finishDrain(String oldSession){
        MasterPlan retry=merge();readyMaster(retry);mutate(retry,false);masterPaired(retry,"COMMITTED");
        reopenAfterCommit(b);reject(()->sessionCheck(oldSession));
        assertThat(openCount(a)+openCount(b)).isZero();
    }
    @Test void partitionRejectsAdmissionAndRetainsUnconfirmedCloseUntilReconnect()throws Exception{
        startFence();
        Path file=root.resolve("synthetic-drain.bin");Files.write(file,new byte[]{37});
        Path control=Files.createDirectory(root.resolve("partition"));
        String session=exchange(issueTicket(a));
        String direct=System.getenv("MRR_TEST_POSTGRES_URL");
        int upstream=java.net.URI.create(direct.substring(5)).getPort();
        assertThat(upstream).isPositive();
        var children=new ArrayList<DrainChild>();
        try(var proxy=new ArchiveDrainPartitionProxy(upstream)){
            String url="jdbc:postgresql://127.0.0.1:"+proxy.port()+"/imgapi";
            try{
                var worker=launchDrainChild(file,a,control,url);children.add(worker);
                awaitDrainChild(worker,"OPEN ");
                String evidence=masterEvidence();
                proxy.partition();
                var refused=launchDrainChild(file,b,null,url);children.add(refused);
                childExit(refused,1);
                assertThat(Files.readString(refused.log())).contains("ADMISSION_CONNECTION_UNAVAILABLE").doesNotContain("OPEN ");
                assertThat(db.queryForObject("SELECT count(*) FROM "+T+" WHERE id=?",Long.class,refused.lease())).isZero();
                drain(a,b);reject(()->sessionCheck(session));
                assertDrainBlocked(evidence);
                mark(control,"close");awaitDrainChild(worker,"CLOSE_UNCONFIRMED");
                assertThat(childState(worker)).isEqualTo("OPEN");assertDrainBlocked(evidence);
                proxy.heal();
                // Reconnection alone cannot clear an uncertain lease.
                assertThat(childState(worker)).isEqualTo("OPEN");assertDrainBlocked(evidence);
                var denied=launchDrainChild(file,b,null,url);children.add(denied);childExit(denied,0);
                assertThat(Files.readString(denied.log())).contains("DENIED");
                assertThat(db.queryForObject("SELECT count(*) FROM "+T+" WHERE id=?",Long.class,denied.lease())).isZero();
                mark(control,"retry");childExit(worker,0);
                assertThat(childState(worker)).isEqualTo("DONE");assertThat(recoverExitedChild(worker)).isZero();
                finishDrain(session);
                System.out.println("LD02 PARTITION workers=3 partition_admission_reject=1 unconfirmed_close=1 mutation_block=3 reconnect_admission_reject=1 durable_done=1 replay_noop=1 retry_commit=1 open=0");
            }finally{
                for(var child:children)if(child.process().isAlive()){
                    child.process().destroyForcibly();assertThat(child.process().waitFor(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                }
            }
        }
    }
    Process supervisor(Path control,Path log,String mode,String... args)throws Exception{
        var command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xmx96m","-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
            ArchiveDrainSupervisor.class.getName(),mode,control.toString()));
        command.addAll(List.of(args));
        var builder=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("MRR_DRAIN_LAB",db.queryForObject("SHOW data_directory",String.class));
        return builder.start();
    }
    void awaitMarker(Path log,String marker)throws Exception{
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline){
            if(Files.exists(log)&&Files.readString(log).contains(marker))return;
            Thread.sleep(25);
        }
        throw new AssertionError("Missing "+marker+": "+(Files.exists(log)?Files.readString(log):"no log"));
    }
    String inspectSupervisor(Path control,String name)throws Exception{
        Path log=control.resolve(name+".log");Process p=supervisor(control,log,"inspect");
        try{
            assertThat(p.waitFor(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            String result=Files.readString(log);assertThat(p.exitValue()).as(result).isZero();return result;
        }finally{if(p.isAlive()){
            p.destroyForcibly();assertThat(p.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }}
    }
    @Test void killedSupervisorRestartReconcilesOrphanWithoutGuessingDeath()throws Exception{
        startFence();
        Path file=root.resolve("synthetic-drain.bin");Files.write(file,new byte[]{37});
        Path control=Files.createDirectory(root.resolve("supervised"));
        String session=exchange(issueTicket(a));
        UUID lease=UUID.randomUUID();String owner="synthetic-process-"+UUID.randomUUID();
        Path supervisorLog=control.resolve("supervisor.log"),workerLog=control.resolve("worker.log");
        Process original=supervisor(control,supervisorLog,"spawn",lease.toString(),Long.toString(a),
            Long.toString(generation(a)),scopeHash(a),owner,file.toString());
        ProcessHandle orphan=null;
        try{
            awaitMarker(supervisorLog,"SUPERVISING ");awaitMarker(workerLog,"OPEN ");
            // JVM 提示也写入该日志。只核对本次启动的直接子进程和完整的监督标记行。
            var children = original.children().toList();
            assertThat(children).hasSize(1);
            orphan = children.getFirst();
            assertThat(Files.readAllLines(supervisorLog).stream()
                    .filter(line -> line.startsWith("SUPERVISING ")).toList())
                    .containsExactly("SUPERVISING " + orphan.pid());
            assertThat(orphan.isAlive()).isTrue();
            assertThat(Files.readAllLines(control.resolve("receipt"))).containsExactly(lease.toString(),owner);
            String evidence=masterEvidence();
            drain(a,b);original.destroyForcibly();
            assertThat(original.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(original.exitValue()).isNotZero();assertThat(orphan.isAlive()).isTrue();
            assertThat(inspectSupervisor(control,"recovery-before")).contains("RECONCILE OPEN","RECOVERY_BLOCKED");
            assertThat(openCount(a)).isEqualTo(1);reject(()->sessionCheck(session));
            assertDrainBlocked(evidence);
            mark(control,"close");awaitMarker(workerLog,"DONE");
            assertThat(inspectSupervisor(control,"recovery-after")).contains("RECONCILE DONE").doesNotContain("RECOVERY_BLOCKED");
            assertThat(inspectSupervisor(control,"recovery-replay")).contains("RECONCILE DONE");
            assertThat(db.queryForObject("SELECT count(*) FROM "+T+" WHERE id=? AND artifact=? AND state='DONE'",Long.class,lease,owner)).isEqualTo(1);
            finishDrain(session);
            System.out.println("LD02 SUPERVISOR killed=1 orphan_survived=1 fresh_supervisors=3 recovery_blocked=1 mutation_block=1 durable_done=1 replay_noop=1 retry_commit=1 open=0");
        }finally{
            // If startup failed before the orphan was recorded, clean only this launched supervisor's descendants.
            if(original.isAlive()){
                original.descendants().forEach(ProcessHandle::destroyForcibly);
                original.destroyForcibly();assertThat(original.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            }
            // Do not infer death or cancel based on a PID. Only cleanup the observed test descendant.
            if(orphan!=null&&orphan.isAlive()&&(!Files.exists(workerLog)||!Files.readString(workerLog).contains("DONE")))
                orphan.destroyForcibly();
        }
    }
    @Test void terminalAuditFailureRetainsLeaseUntilDurableClose()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));localize(scan,"audit.png",new byte[]{9});
        String session=exchange(issueTicket(a));
        var handle=open(session,scan);assertThat(handle.readAll()).containsExactly((byte)9);
        db.execute("ALTER TABLE app.mr_external_archive_access_log ADD CONSTRAINT ck_synthetic_fence_terminal CHECK (result<>'SUCCESS') NOT VALID");
        try{
            assertThatThrownBy(handle::close).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(handle::readAll).isInstanceOf(IOException.class);
            assertThat(openCount(a)).isEqualTo(1L);
            drain(a,b);MasterPlan blocked=merge();readyMaster(blocked);
            assertThatThrownBy(()->mutate(blocked,false)).hasMessage("IN_FLIGHT");masterPaired(blocked,"ROLLED_BACK");
        }finally{db.execute("ALTER TABLE app.mr_external_archive_access_log DROP CONSTRAINT ck_synthetic_fence_terminal");handle.close();}
        handle.close();assertThat(openCount(a)).isZero();
        assertThat(db.queryForList("SELECT result FROM app.mr_external_archive_access_log WHERE client_id=? AND action='IMAGE' AND image_id=? ORDER BY id",String.class,client,scan))
            .containsExactly("INTENT","SUCCESS");
        MasterPlan retry=merge();readyMaster(retry);mutate(retry,false);masterPaired(retry,"COMMITTED");reopenAfterCommit(b);
        reject(()->open(session,scan));
        System.out.println("LD02 TERMINAL_AUDIT rollback=1 retained_lease=1 paired_retry=1 mutation_retry=1");
    }
    @Test void clientDisconnectClosesLeaseAndFailedMutationDoesNotReopen()throws Exception{
        startFence();int scan=Math.toIntExact(ids.get(Family.SCAN));localize(scan,"disconnect.png",new byte[]{1,2});
        String session=exchange(issueTicket(a));
        var handle=open(session,scan);
        assertThat(openCount(a)).isEqualTo(1L);
        try(handle){
            assertThatThrownBy(()->handle.copyTo(new OutputStream(){
                @Override public void write(int b)throws IOException{throw new IOException("synthetic disconnect");}
            })).isInstanceOf(IOException.class);
        }
        assertThat(openCount(a)).isZero();
        handle.close();assertThatThrownBy(handle::readAll).isInstanceOf(IOException.class);
        drain(a,b);MasterPlan failed=merge();readyMaster(failed);String before=masterEvidence();
        assertThatThrownBy(()->mutate(failed,true)).hasMessage("INJECTED");masterPaired(failed,"ROLLED_BACK");
        assertThat(masterEvidence()).isEqualTo(before);
        assertThatThrownBy(()->reopenAfterCommit(a)).hasMessage("NOT_DRAINED_OR_NOT_COMMITTED");
        reject(()->sessionCheck(session));reject(()->issueTicket(b));
        MasterPlan p=merge();readyMaster(p);mutate(p,false);masterPaired(p,"COMMITTED");reopenAfterCommit(b);
        reject(()->sessionCheck(session));
    }
}
