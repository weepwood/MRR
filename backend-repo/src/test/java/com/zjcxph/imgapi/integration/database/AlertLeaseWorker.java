package com.zjcxph.imgapi.integration.database;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Duration;
import java.util.UUID;

/** Separate JVM, synthetic cluster only. One in-flight HTTP request per worker. */
public final class AlertLeaseWorker {
    record Claim(UUID id, String kind, UUID open, UUID token, int attempts) {}
    static Claim claim(Connection c) throws SQLException {
        try(var p=c.prepareStatement("""
            WITH candidate AS (
              SELECT d.notification_id FROM app.mrr_test_gap_delivery d
              WHERE d.delivered_at IS NULL AND d.next_attempt_at<=clock_timestamp()
                AND (d.lease_until IS NULL OR d.lease_until<=clock_timestamp())
                AND (d.kind='OPEN' OR EXISTS(SELECT 1 FROM app.mrr_test_gap_delivery o
                    WHERE o.correlation_id=d.correlation_id AND o.kind='OPEN' AND o.delivered_at IS NOT NULL))
              ORDER BY d.next_attempt_at,d.notification_id LIMIT 1 FOR UPDATE OF d SKIP LOCKED
            )
            UPDATE app.mrr_test_gap_delivery d SET lease_token=gen_random_uuid(),
                lease_until=clock_timestamp()+interval '5 seconds',attempts=attempts+1
            FROM candidate WHERE d.notification_id=candidate.notification_id
            RETURNING d.notification_id,d.kind,
                (SELECT o.notification_id FROM app.mrr_test_gap_delivery o
                 WHERE o.correlation_id=d.correlation_id AND o.kind='OPEN'),
                d.lease_token,d.attempts
            """);var r=p.executeQuery()){
            return r.next()?new Claim(r.getObject(1,UUID.class),r.getString(2),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getInt(5)):null;
        }
    }
    static int finish(Connection c, UUID id, UUID token, boolean ok) throws SQLException {
        try(var p=c.prepareStatement(ok?"""
            UPDATE app.mrr_test_gap_delivery SET delivered_at=clock_timestamp(),lease_token=NULL,lease_until=NULL
            WHERE notification_id=? AND lease_token=? AND lease_until>clock_timestamp() AND delivered_at IS NULL
            """:"""
            UPDATE app.mrr_test_gap_delivery SET next_attempt_at=clock_timestamp()+make_interval(secs=>power(2,least(attempts-1,3))::double precision),
              lease_token=NULL,lease_until=NULL
            WHERE notification_id=? AND lease_token=? AND lease_until>clock_timestamp() AND delivered_at IS NULL
            """)){
            p.setObject(1,id);p.setObject(2,token);return p.executeUpdate();
        }
    }
    static long heap(){return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();}
    public static void main(String[] args) throws Exception {
        if(args.length!=2||!System.getenv().getOrDefault("MRR_TEST_POSTGRES_URL","").matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/imgapi")
            ||!System.getenv().getOrDefault("MRR_TEST_G04_LAB","").matches("/(?:private/)?tmp/mrr-it-[^/]+/data"))
            throw new IllegalStateException("Synthetic loopback lab required");
        int port=Integer.parseInt(args[0]);String mode=args[1];
        if(port<1024||port>65535||!java.util.Set.of("drain","probe","crash").contains(mode))throw new IllegalArgumentException();
        long started=System.nanoTime(),initial=heap(),peak=initial,claimed=0,delivered=0,failed=0,fenced=0,idle=0;
        try(Connection c=DriverManager.getConnection(System.getenv("MRR_TEST_POSTGRES_URL"),System.getenv("MRR_TEST_POSTGRES_USERNAME"),System.getenv("MRR_TEST_POSTGRES_PASSWORD"));
            HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build()){
            try(var s=c.createStatement();var r=s.executeQuery("SHOW data_directory")){
                if(!r.next()||!r.getString(1).equals(System.getenv("MRR_TEST_G04_LAB")))throw new IllegalStateException("Wrong lab");
            }
            try(var s=c.createStatement()){s.execute("SET statement_timeout='3s'");s.execute("SET lock_timeout='1s'");}
            if(mode.equals("probe")){
                if(claim(c)!=null)throw new AssertionError("Unexpired lease was reclaimed");
                System.out.printf("G04_WORKER_PROBE pid=%d blocked=1%n",ProcessHandle.current().pid());return;
            }
            while(System.nanoTime()-started<Duration.ofMinutes(3).toNanos()){
                Claim item=claim(c);
                if(item==null){
                    try(var s=c.createStatement();var r=s.executeQuery("SELECT EXISTS(SELECT 1 FROM app.mrr_test_gap_delivery WHERE delivered_at IS NULL)")){
                        r.next();if(!r.getBoolean(1))break;
                    }
                    idle++;Thread.sleep(25);continue;
                }
                claimed++;
                String body="{\"notificationId\":\""+item.id()+"\",\"kind\":\""+item.kind()+"\",\"alertId\":\""+item.open()+"\"}";
                boolean ok;
                try{
                    int code=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/alerts"))
                        .timeout(Duration.ofSeconds(2)).header("Content-Type","application/json")
                        .header("Idempotency-Key",item.id().toString()).POST(HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8)).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode();
                    ok=code>=200&&code<300;
                }catch(java.io.IOException ex){ok=false;}
                if(mode.equals("crash")){
                    if(!ok)throw new AssertionError("Crash fixture did not receive 2xx");
                    System.out.printf("G04_WORKER_CRASH pid=%d accepted_before_ack=1%n",ProcessHandle.current().pid());
                    System.out.flush();Runtime.getRuntime().halt(42);
                }
                if(finish(c,item.id(),item.token(),ok)==0)fenced++;
                else if(ok)delivered++;else failed++;
                if(claimed%16==0)peak=Math.max(peak,heap());
            }
            try(var s=c.createStatement();var r=s.executeQuery("SELECT count(*) FROM app.mrr_test_gap_delivery WHERE delivered_at IS NULL")){
                r.next();if(r.getLong(1)!=0)throw new AssertionError("Drain deadline exceeded");
            }
        }
        peak=Math.max(peak,heap());
        System.out.printf(java.util.Locale.ROOT,"G04_WORKER pid=%d claims=%d delivered=%d failed=%d fenced=%d idle=%d heap_initial=%d heap_peak=%d seconds=%.3f%n",
            ProcessHandle.current().pid(),claimed,delivered,failed,fenced,idle,initial,peak,(System.nanoTime()-started)/1e9);
    }
}
