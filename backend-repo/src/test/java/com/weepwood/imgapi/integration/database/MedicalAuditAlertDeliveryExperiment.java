package com.weepwood.imgapi.integration.database;

import com.sun.net.httpserver.HttpServer;
import com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor;
import com.weepwood.imgapi.audit.MedicalAuditGapMonitor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ArchiveReconciliationController;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import com.weepwood.imgapi.utils.AuthContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import javax.sql.DataSource;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Test-only proof of a durable outbox with an actual loopback HTTP receiver.
 * No production transport, configuration, scheduler, or destination is registered. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAuditAdmissionInterceptor.class,MedicalAccess.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class MedicalAuditAlertDeliveryExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource ds;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    @Autowired MedicalAuditAdmissionInterceptor gate;
    static final String PATH="/api/v1/system/data-relations/reconciliation/rows";
    static final String MARK="synthetic-private-marker";
    long actor;
    boolean guarded;
    SimpleMeterRegistry metrics;
    MedicalAuditGapMonitor monitor;
    Receiver receiver;
    final ArchiveReconciliationService business=mock(ArchiveReconciliationService.class);
    final ArchiveReconciliationController controller=new ArchiveReconciliationController(business);
    HandlerMethod handler;
    Instant now=Instant.parse("2026-12-11T00:00:00Z");

    @BeforeEach void setup() throws Exception {
        assertThat(Boolean.getBoolean("mrr.test.g04.delivery.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches(SyntheticPostgresLab::matches, "isolated runner data directory");
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        assertThat(count("medical_audit_event")).isZero();
        assertThat(count("medical_audit_gap")).isZero();
        guarded=true;
        new ResourceDatabasePopulator(new ClassPathResource("contracts/g04-isolated-alert-outbox.sql")).execute(ds);
        actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-delivery-"+UUID.randomUUID());
        metrics=new SimpleMeterRegistry();monitor=new MedicalAuditGapMonitor(jdbc,access,manager,metrics);
        handler=new HandlerMethod(controller,ArchiveReconciliationController.class.getMethod("rows",String.class,Long.class,Long.class,int.class,jakarta.servlet.http.HttpServletResponse.class));
        when(business.page("MASTER",null,null,50)).thenReturn(new ArchiveReconciliationService.Page(List.of(),null,null));
        receiver=new Receiver();
    }
    @AfterEach void cleanup() {
        AuthContext.clear();
        if(receiver!=null)receiver.close();
        if(metrics!=null)metrics.close();
        if(!guarded)return;
        jdbc.execute("DROP TABLE IF EXISTS app.mrr_test_gap_delivery");
        jdbc.update("DELETE FROM app.medical_audit_gap WHERE correlation_id IN (SELECT correlation_id FROM app.medical_audit_event WHERE actor_id=?)",actor);
        jdbc.update("DELETE FROM app.medical_audit_event WHERE actor_id=?",actor);
        jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long count(String table){return jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    record Pending(MockHttpServletRequest request,MockHttpServletResponse response,String correlation) {}
    Pending admit() throws Exception {
        var req=new MockHttpServletRequest("GET",PATH);
        String trace=MARK+"-"+UUID.randomUUID();
        req.setAttribute("requestId",trace);
        var session=new AuthSession();session.setId(actor);session.setRoleCode("ADMIN");
        req.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session);
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,PATH);
        req.setQueryString("kind=MASTER&ignored="+MARK);
        var res=new MockHttpServletResponse();
        assertThat(gate.preHandle(req,res,handler)).isTrue();
        String id=jdbc.queryForObject("SELECT correlation_id FROM app.medical_audit_event WHERE request_id=? AND phase='INTENT'",String.class,trace);
        return new Pending(req,res,id);
    }
    void complete(Pending pending) throws Exception{
        controller.rows("MASTER",null,null,50,pending.response());
        pending.response().setStatus(200);
        gate.afterCompletion(pending.request(),pending.response(),handler,null);
        gate.afterCompletion(pending.request(),pending.response(),handler,null);
        assertThat(pending.response().getStatus()).isEqualTo(200);
    }
    Pending gap() throws Exception{
        Pending pending=admit();
        assertThat(jdbc.update("UPDATE app.medical_audit_event SET observed_at=CURRENT_TIMESTAMP-interval '11 minutes' WHERE correlation_id=? AND phase='INTENT'",pending.correlation())).isEqualTo(1);
        assertThat(monitor.sweep().detected()).isEqualTo(1);
        return pending;
    }
    record Item(UUID id,String kind,UUID openId,int attempts) {}
    record State(UUID id,int attempts,Instant next,boolean delivered) {}
    State state(String kind){
        return jdbc.queryForObject("SELECT notification_id,attempts,next_attempt_at,delivered_at FROM app.mrr_test_gap_delivery WHERE kind=?",
            (rs,n)->new State(rs.getObject(1,UUID.class),rs.getInt(2),rs.getTimestamp(3).toInstant(),rs.getTimestamp(4)!=null),kind);
    }
    enum Tick { IDLE, DELIVERED, RETRY }

    /** Explicitly single-dispatcher prototype. Poll/reconcile are separate from business transactions.
     * Stable ID plus receiver dedup, not exactly-once network delivery. */
    static final class Dispatcher implements AutoCloseable {
        final JdbcTemplate db;
        final URI endpoint;
        final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build();
        Dispatcher(JdbcTemplate db,int port){
            this.db=db;endpoint=URI.create("http://127.0.0.1:"+port+"/alerts");
        }
        int discover(Instant now){
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            int a=db.update("""
                INSERT INTO app.mrr_test_gap_delivery(correlation_id,kind,next_attempt_at)
                SELECT g.correlation_id,'OPEN',? FROM app.medical_audit_gap g
                WHERE NOT EXISTS(SELECT 1 FROM app.mrr_test_gap_delivery d WHERE d.correlation_id=g.correlation_id AND d.kind='OPEN')
                ORDER BY g.detected_at,g.correlation_id LIMIT 100 ON CONFLICT DO NOTHING
                """,Timestamp.from(now));
            int b=db.update("""
                INSERT INTO app.mrr_test_gap_delivery(correlation_id,kind,next_attempt_at)
                SELECT g.correlation_id,'RECOVERED',? FROM app.medical_audit_gap g
                JOIN app.mrr_test_gap_delivery o ON o.correlation_id=g.correlation_id AND o.kind='OPEN'
                WHERE g.recovered_at IS NOT NULL AND NOT EXISTS(SELECT 1 FROM app.mrr_test_gap_delivery d WHERE d.correlation_id=g.correlation_id AND d.kind='RECOVERED')
                ORDER BY g.recovered_at,g.correlation_id LIMIT 100 ON CONFLICT DO NOTHING
                """,Timestamp.from(now));
            return a+b;
        }
        static long delay(int attempt){return 1L<<Math.min(attempt-1,3);}
        Tick tick(Instant now) throws InterruptedException {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            List<Item> due=db.query("""
                SELECT d.notification_id,d.kind,o.notification_id,d.attempts
                FROM app.mrr_test_gap_delivery d JOIN app.mrr_test_gap_delivery o
                  ON o.correlation_id=d.correlation_id AND o.kind='OPEN'
                WHERE d.delivered_at IS NULL AND d.next_attempt_at<=?
                  AND (d.kind='OPEN' OR o.delivered_at IS NOT NULL)
                ORDER BY d.next_attempt_at,d.notification_id LIMIT 1
                """,(rs,n)->new Item(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,UUID.class),rs.getInt(4)),Timestamp.from(now));
            if(due.isEmpty())return Tick.IDLE;
            Item item=due.getFirst();
            // Exact allowlist: only generated delivery IDs and operational event kind.
            String body="{\"notificationId\":\""+item.id()+"\",\"kind\":\""+item.kind()+"\",\"alertId\":\""+item.openId()+"\"}";
            var req=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(1))
                .header("Content-Type","application/json").header("Idempotency-Key",item.id().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            boolean ok;
            try{
                int code=http.send(req,HttpResponse.BodyHandlers.discarding()).statusCode();
                ok=code>=200&&code<300;
            }catch(IOException ex){ok=false;}
            // No HTTP call occurs inside a DB transaction; update failure leaves item due.
            int n=item.attempts()+1;
            int changed=ok?db.update("UPDATE app.mrr_test_gap_delivery SET attempts=?,delivered_at=? WHERE notification_id=? AND delivered_at IS NULL AND attempts=?",n,Timestamp.from(now),item.id(),item.attempts()):
                db.update("UPDATE app.mrr_test_gap_delivery SET attempts=?,next_attempt_at=? WHERE notification_id=? AND delivered_at IS NULL AND attempts=?",n,Timestamp.from(now.plusSeconds(delay(n))),item.id(),item.attempts());
            assertThat(changed).isEqualTo(1);
            return ok?Tick.DELIVERED:Tick.RETRY;
        }
        @Override public void close(){http.close();}
    }
    enum Reply { FAIL_503, FAIL_429, ACCEPT_503, OK, TIMEOUT }
    record Hit(String id,String body) {}
    static final class Receiver implements AutoCloseable {
        final HttpServer server;
        final ExecutorService executor=Executors.newCachedThreadPool();
        final Queue<Reply> replies=new ConcurrentLinkedQueue<>();
        final List<Hit> hits=new CopyOnWriteArrayList<>();
        final Map<String,String> accepted=new ConcurrentHashMap<>();
        final List<String> acceptanceOrder=new CopyOnWriteArrayList<>();
        final List<String> errors=new CopyOnWriteArrayList<>();
        final CountDownLatch timeoutEntered=new CountDownLatch(1),timeoutRelease=new CountDownLatch(1);
        Receiver() throws IOException{
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
            server.setExecutor(executor);
            server.createContext("/alerts",exchange->{
                try(exchange){
                    String id=exchange.getRequestHeaders().getFirst("Idempotency-Key");
                    String body=new String(exchange.getRequestBody().readNBytes(1025),StandardCharsets.UTF_8);
                    if(!"POST".equals(exchange.getRequestMethod())||id==null||!body.matches("\\{\"notificationId\":\"[0-9a-f-]{36}\",\"kind\":\"(OPEN|RECOVERED)\",\"alertId\":\"[0-9a-f-]{36}\"\\}")||!body.contains("\"notificationId\":\""+id+"\"")){
                        errors.add("invalid envelope");exchange.sendResponseHeaders(400,-1);return;
                    }
                    hits.add(new Hit(id,body));
                    Reply reply=Objects.requireNonNullElse(replies.poll(),Reply.OK);
                    if(reply==Reply.TIMEOUT){
                        timeoutEntered.countDown();
                        try{timeoutRelease.await(5,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}
                        return;
                    }
                    if(reply==Reply.OK||reply==Reply.ACCEPT_503){
                        String old=accepted.putIfAbsent(id,body);
                        if(old==null)acceptanceOrder.add(id);
                        else if(!old.equals(body)){errors.add("same ID with different body");exchange.sendResponseHeaders(409,-1);return;}
                    }
                    exchange.sendResponseHeaders(switch(reply){case FAIL_503,ACCEPT_503->503;case FAIL_429->429;default->204;},-1);
                }
            });
            server.start();
        }
        int port(){return server.getAddress().getPort();}
        public void close(){timeoutRelease.countDown();server.stop(0);executor.shutdownNow();}
    }

    Dispatcher dispatcher(){return new Dispatcher(jdbc,receiver.port());}
    void assertCleanPayload(String correlation){
        assertThat(receiver.errors).isEmpty();
        for(Hit h:receiver.hits)assertThat(h.body()).doesNotContain(correlation,MARK,PATH,"actor_id","request_id","target","bah","sjh");
    }
    void advance(long seconds){now=now.plusSeconds(seconds);}
    void assertRetry(Dispatcher d,String kind,long delay) throws Exception{
        State before=state(kind);
        assertThat(d.tick(now)).isEqualTo(Tick.RETRY);
        State after=state(kind);
        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.attempts()).isEqualTo(before.attempts()+1);
        assertThat(after.next()).isEqualTo(now.plusSeconds(delay));
        assertThat(after.delivered()).isFalse();
        int hits=receiver.hits.size();
        assertThat(d.tick(after.next().minusMillis(1))).isEqualTo(Tick.IDLE);
        assertThat(receiver.hits).hasSize(hits);
        advance(delay);
    }
    @Test void retryDedupRecoveryAndBusinessIndependence() throws Exception{
        Pending old=gap();
        receiver.replies.addAll(List.of(Reply.FAIL_503,Reply.FAIL_429,Reply.ACCEPT_503,Reply.OK,Reply.OK));
        UUID id;
        try(Dispatcher d=dispatcher()){
            assertThat(d.discover(now)).isEqualTo(1);
            assertThat(d.discover(now)).isZero();
            id=state("OPEN").id();
            assertRetry(d,"OPEN",1);
            // During a failed alert, a different actual admission + original handler completes normally.
            complete(admit());
            assertThat(count("medical_audit_event")).isEqualTo(3);
            assertThat(monitor.sweep().recovered()).isZero();
            // Recovery is only caused by the original request's actual completion.
            complete(old);
            assertThat(monitor.sweep().recovered()).isEqualTo(1);
            assertThat(d.discover(now)).isEqualTo(1);
            assertThat(d.discover(now)).isZero();
            assertThat(state("RECOVERED").attempts()).isZero();
            assertThat(count("medical_audit_event")).isEqualTo(4);
            verify(business,times(2)).page("MASTER",null,null,50);
        }
        try(Dispatcher restarted=dispatcher()){
            assertThat(state("OPEN").id()).isEqualTo(id);
            assertThat(state("OPEN").attempts()).isEqualTo(1);
            assertRetry(restarted,"OPEN",2);
            assertRetry(restarted,"OPEN",4);
            assertThat(receiver.accepted).hasSize(1);
            assertThat(state("RECOVERED").attempts()).isZero();
            assertThat(restarted.tick(now)).isEqualTo(Tick.DELIVERED);
            assertThat(state("OPEN").attempts()).isEqualTo(4);
            assertThat(restarted.tick(now)).isEqualTo(Tick.DELIVERED);
            assertThat(state("RECOVERED").attempts()).isEqualTo(1);
            assertThat(receiver.hits).hasSize(5);
            assertThat(receiver.accepted).hasSize(2);
            assertThat(receiver.acceptanceOrder).containsExactly(id.toString(),state("RECOVERED").id().toString());
            assertThat(receiver.accepted.get(state("RECOVERED").id().toString())).contains("\"alertId\":\""+id+"\"");
            assertThat(monitor.sweep().recovered()).isZero();
            assertThat(restarted.discover(now)).isZero();
            advance(60);
            assertThat(restarted.tick(now)).isEqualTo(Tick.IDLE);
            assertThat(count("medical_audit_event")).isEqualTo(4);
            verifyNoMoreInteractions(business);
            assertCleanPayload(old.correlation());
        }
        System.out.println("G04_DELIVERY requests=5 http_failures=3 retry_delays=1,2,4 early_blocked=3 unique_receipts=2 receiver_duplicate=1 recovery=1 restart_state=1 business_completed=2 replay=0");
    }
    @Test void timeoutAndCappedBackoffRetainPending() throws Exception{
        Pending old=gap();
        try(Dispatcher d=dispatcher()){
            assertThat(d.discover(now)).isEqualTo(1);
            receiver.replies.add(Reply.TIMEOUT);
            long start=System.nanoTime();
            assertRetry(d,"OPEN",1);
            double elapsed=(System.nanoTime()-start)/1e9;
            assertThat(receiver.timeoutEntered.getCount()).isZero();
            assertThat(elapsed).isBetween(0.8,4.0);
            receiver.timeoutRelease.countDown();
            for(long delay:List.of(2L,4L,8L,8L,8L)){
                receiver.replies.add(Reply.FAIL_503);assertRetry(d,"OPEN",delay);
            }
            assertThat(receiver.accepted).isEmpty();
            assertThat(state("OPEN").attempts()).isEqualTo(6);
            assertThat(count("medical_audit_event")).isEqualTo(1);
            assertThat(monitor.sweep().recovered()).isZero();
            assertThat(d.discover(now)).isZero();
            assertThat(count("mrr_test_gap_delivery")).isEqualTo(1);
            assertThat(d.tick(now)).isEqualTo(Tick.DELIVERED);
            assertThat(receiver.hits).hasSize(7);
            assertThat(receiver.accepted).hasSize(1);
            assertThat(state("OPEN").attempts()).isEqualTo(7);
            assertThat(count("medical_audit_event")).isEqualTo(1);
            verifyNoInteractions(business);
            assertCleanPayload(old.correlation());
            System.out.printf(Locale.ROOT,"G04_BACKOFF timeout=1 timeout_seconds=%.3f http_failures=5 retry_delays=1,2,4,8,8,8 early_blocked=6 retained=1 eventual_delivery=1 recovery=0%n",elapsed);
        }
    }
    @Test void concurrentDiscoveryAndLostLocalAcknowledgement() throws Exception{
        Pending old=gap();
        var pool=Executors.newFixedThreadPool(2);
        try(Dispatcher first=dispatcher();Dispatcher second=dispatcher()){
            var start=new CountDownLatch(1);
            var a=pool.submit(()->{start.await();return first.discover(now);});
            var b=pool.submit(()->{start.await();return second.discover(now);});
            start.countDown();
            assertThat(a.get(5,TimeUnit.SECONDS)+b.get(5,TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(count("mrr_test_gap_delivery")).isEqualTo(1);
            UUID id=state("OPEN").id();
            jdbc.execute("ALTER TABLE app.mrr_test_gap_delivery ADD CONSTRAINT ck_test_delivery_ack CHECK(delivered_at IS NULL)");
            assertThatThrownBy(()->first.tick(now)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(receiver.accepted).hasSize(1);
            assertThat(state("OPEN").delivered()).isFalse();
            assertThat(state("OPEN").attempts()).isZero();
            jdbc.execute("ALTER TABLE app.mrr_test_gap_delivery DROP CONSTRAINT ck_test_delivery_ack");
            assertThat(second.tick(now)).isEqualTo(Tick.DELIVERED);
            assertThat(state("OPEN").id()).isEqualTo(id);
            assertThat(receiver.hits).hasSize(2);
            assertThat(receiver.accepted).hasSize(1);
            assertThat(receiver.hits.getFirst()).isEqualTo(receiver.hits.getLast());
            assertThat(second.discover(now)).isZero();
            assertThat(second.tick(now)).isEqualTo(Tick.IDLE);
            assertThat(count("medical_audit_event")).isEqualTo(1);
            verifyNoInteractions(business);
            assertCleanPayload(old.correlation());
            System.out.println("G04_DELIVERY_ACK concurrent_discover=2 unique_outbox=1 lost_db_ack=1 requests=2 receiver_duplicate=1 unique_receipt=1 retry_delivered=1 business_replay=0");
        }finally{pool.shutdownNow();assertThat(pool.awaitTermination(5,TimeUnit.SECONDS)).isTrue();}
    }
}
