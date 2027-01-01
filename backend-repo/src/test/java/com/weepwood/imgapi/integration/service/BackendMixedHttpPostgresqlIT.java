package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ImageDeliveryProperties;
import com.weepwood.imgapi.controller.DataQualityController;
import com.weepwood.imgapi.controller.ScanController;
import com.weepwood.imgapi.handler.GlobalExceptionHandler;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.interceptors.LoginInterceptor;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.mapper.SystemSettingMapper;
import com.weepwood.imgapi.security.TokenBlacklist;
import com.weepwood.imgapi.service.DeveloperApiAccessService;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.service.impl.DataQualityServiceImpl;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import com.weepwood.imgapi.utils.JwtUtil;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Real loopback HTTP, production MVC handlers, JWT authorization, MyBatis/JDBC and isolated PG16.
 *  Does not load the deployed application, Nginx, logging interceptors or actual storage. */
@MybatisTest
@org.springframework.test.context.ContextConfiguration(classes = com.weepwood.imgapi.ImageApiApplication.class)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"mybatis.configuration.map-underscore-to-camel-case=true",
        "mybatis.mapper-locations=classpath*:mapper/*.xml"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BackendMixedHttpPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired AuthUserMapper users;
    @Autowired com.weepwood.imgapi.mapper.LogMapper accessLogs;
    @Autowired com.weepwood.imgapi.mapper.AuthRoleMapper authRoles;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired ScanMapper scans;
    @Autowired SystemSettingMapper settings;
    @TempDir Path directory;

    @Test
    void mixedReadsUseRealAuthorizationAndPoolWhileQualityRunExecutes() throws Exception {
        String role = "SYNTHETIC_HTTP_TEST";
        String username = "synthetic-http-test";
        long run = 0;
        long manualRun = 0;
        var metrics = new SimpleMeterRegistry();
        var service = new DataQualityServiceImpl(jdbc, metrics);
        ReflectionTestUtils.setField(service, "sampleLimit", 10);
        ReflectionTestUtils.setField(service, "retentionDays", 90);
        var constructor = Class.forName("com.weepwood.imgapi.service.impl.DataQualityCheckDefinition")
                .getDeclaredConstructor(String.class, String.class, String.class, String.class, String.class);
        constructor.setAccessible(true);
        ReflectionTestUtils.setField(service, "checks", List.of(constructor.newInstance("HTTP_TEST", "synthetic", "WARNING",
                "SELECT 0::bigint FROM pg_sleep(2)", "SELECT 1")));
        var blacklist = new TokenBlacklist(jdbc);
        var mode = new DeveloperModeService(settings, false, "127.0.0.1,::1", new ImageDeliveryProperties());
        var login = new LoginInterceptor(users, mode, new DeveloperApiAccessService(settings, mode));
        var tomcat = new Tomcat();
        tomcat.setBaseDir(directory.toString());
        tomcat.setPort(0);
        var connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");
        var context = tomcat.addContext("", directory.toString());
        var mvc = new AnnotationConfigWebApplicationContext();
        mvc.register(MvcConfig.class);
        mvc.addBeanFactoryPostProcessor(factory -> {
            factory.registerSingleton("loginInterceptor", login);
            factory.registerSingleton("qualityController", new DataQualityController(service));
            factory.registerSingleton("scanController", new ScanController(new ScanServiceImpl(scans, null, org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class)), null));
        });
        var servlet = Tomcat.addServlet(context, "mvc", new DispatcherServlet(mvc));
        servlet.setLoadOnStartup(1);
        context.addServletMappingDecoded("/", "mvc");
        String token = null;
        var workers = Executors.newFixedThreadPool(9);
        try {
            jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'system:read,system:manage,record:read')", role, role);
            long userId = jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,display_name,password_hash,role_code,status,must_change_password,password_version) VALUES (?,?, 'synthetic-not-a-password',?,'active',false,1) RETURNING id", Long.class, username, username, role);
            jdbc.update("UPDATE app.mr_auth_user SET contact_info='synthetic-contact' WHERE id=?", userId);
            var fullUser = users.findById(userId);
            var sessionUser = users.findSessionById(userId);
            assertThat(fullUser.getPasswordHash()).isNotNull();
            assertThat(fullUser.getContactInfo()).isEqualTo("synthetic-contact");
            assertThat(sessionUser.getPasswordHash()).isNull();
            assertThat(sessionUser.getContactInfo()).isNull();
            assertThat(sessionUser.getPermissions()).containsExactlyElementsOf(fullUser.getPermissions());
            assertThat(sessionUser.effectivePasswordVersion()).isEqualTo(fullUser.effectivePasswordVersion());
            run = jdbc.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','synthetic-http-test') RETURNING id", Long.class);
            jdbc.update("INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_id) VALUES (?,'HTTP_TEST','synthetic','WARNING','synthetic-http')", run);
            jdbc.update("""
                    INSERT INTO app.mr_scan(bah,brxh,filename,folder,uploadflag,pages)
                    SELECT '7654300','7654300','synthetic-http-' || n || '.jpg','synthetic-http',1,n
                    FROM generate_series(1,10000) n
                    """);
            jdbc.execute("ANALYZE app.mr_scan");
            long anchor = jdbc.queryForObject("SELECT id FROM app.mr_scan ORDER BY id LIMIT 1 OFFSET 7979", Long.class);
            for (String plan : List.of(
                    "EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM app.mr_scan ORDER BY id LIMIT 20 OFFSET 7980",
                    "EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM app.mr_scan WHERE id > " + anchor + " ORDER BY id LIMIT 20",
                    "EXPLAIN (ANALYZE, BUFFERS) SELECT count(*) FROM app.mr_scan")) {
                System.out.println("MRR_HTTP_QUERY_PLAN " + plan);
                jdbc.queryForList(plan, String.class).forEach(System.out::println);
            }
            JwtUtil.configure("synthetic-http-test-key-not-used-outside-test-0123456789");
            var session = new AuthSession();
            session.setId(userId); session.setUsername(username); session.setPasswordVersion(1); session.setStatus("active");
            token = JwtUtil.getToken(session);
            final String bearer = token;
            tomcat.start();
            String base = "http://127.0.0.1:" + connector.getLocalPort();
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            List<String> paths = List.of("/api/v1/system/data-quality/summary",
                    "/api/v1/system/data-quality/issues?limit=10&runId=" + run,
                    "/api/v1/scan/page?page=400&size=20",
                    "/api/v1/scan/cursor?afterId=0&size=20");
            for (int i=0; i<16; i++) assertOk(send(client, base, paths.get(i%4), bearer, false));
            // The optional SQL counters are enabled only by the dedicated isolated lab runner.
            boolean sqlStats = "1".equals(System.getenv("MRR_TEST_HTTP_SQL_STATS"));
            long[] before = sqlStats ? sqlCounts() : new long[0];
            var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
            var activePeak = new AtomicInteger();
            var waitPeak = new AtomicInteger();
            var sampler = Executors.newSingleThreadScheduledExecutor();
            sampler.scheduleAtFixedRate(() -> {
                activePeak.accumulateAndGet(pool.getActiveConnections(), Math::max);
                waitPeak.accumulateAndGet(pool.getThreadsAwaitingConnection(), Math::max);
            }, 0, 5, TimeUnit.MILLISECONDS);
            long started = System.nanoTime();
            List<Long> durations = new ArrayList<>();
            try {
                var background = workers.submit(() -> send(client, base, "/api/v1/system/data-quality/run", bearer, true));
                List<Future<List<Long>>> jobs = new ArrayList<>();
                for (int i=0; i<8; i++) {
                    final int worker = i;
                    jobs.add(workers.submit(() -> {
                        List<Long> local = new ArrayList<>();
                        for (int j=0; j<500; j++) {
                            long tick = System.nanoTime();
                            assertOk(send(client, base, paths.get((j+worker)%4), bearer, false));
                            local.add(System.nanoTime()-tick);
                        }
                        return local;
                    }));
                }
                for (var job : jobs) durations.addAll(job.get(40, TimeUnit.SECONDS));
                long elapsed = System.nanoTime() - started;
                var backgroundResponse = background.get(10, TimeUnit.SECONDS);
                assertOk(backgroundResponse);
                manualRun = new com.fasterxml.jackson.databind.ObjectMapper().readTree(backgroundResponse.body())
                        .path("data").path("latestRun").path("id").asLong();
                assertThat(manualRun).isGreaterThan(run);
                assertThat(durations).hasSize(4000);
                long[] sorted = durations.stream().mapToLong(Long::longValue).sorted().toArray();
                System.out.printf(Locale.ROOT, "MRR_HTTP_MIXED requests=%d errors=0 seconds=%.3f rps=%.2f p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f pool_active_peak=%d pool_wait_peak=%d%n",
                        sorted.length, elapsed/1e9, sorted.length/(elapsed/1e9), percentile(sorted,.50), percentile(sorted,.95), percentile(sorted,.99), activePeak.get(), waitPeak.get());
                if (sqlStats) {
                    long[] after = sqlCounts();
                    for(int i=0;i<after.length;i++) after[i]-=before[i];
                    System.out.println("MRR_HTTP_SQL_COUNTS [revocation,user_lookup,scan_count,scan_page,scan_cursor,quality_pinned]=" + Arrays.toString(after));
                    assertThat(after).containsExactly(0,4001,1000,1000,1000,1000);
                }
            } finally {
                sampler.shutdownNow();
            }
            // Real role change and token revocation must affect the next request.
            jdbc.update("UPDATE app.mr_auth_role SET permissions='system:read' WHERE code=?", role);
            assertOk(send(client, base, paths.getFirst(), bearer, false));
            var forbidden = send(client, base, paths.get(1), bearer, false);
            assertThat(forbidden.statusCode()).isEqualTo(403);
            assertThat(forbidden.body()).doesNotContain("synthetic-http");
            var verified = JwtUtil.verifyToken(bearer);
            blacklist.revoke(verified.jti(), verified.expiresAtMillis());
            assertThat(send(client, base, paths.getFirst(), bearer, false).statusCode()).isEqualTo(401);
            assertThat(pool.getActiveConnections()).isZero();
        } finally {
            workers.shutdownNow();
            try { tomcat.stop(); } finally { tomcat.destroy(); mvc.close(); }
            metrics.close();
            jdbc.update("DELETE FROM app.mr_scan WHERE folder='synthetic-http'");
            if (run > 0) jdbc.update("DELETE FROM app.mrr_data_quality_run WHERE id=?", run);
            if (manualRun > 0) jdbc.update("DELETE FROM app.mrr_data_quality_run WHERE id=? AND triggered_by='manual'", manualRun);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE username=?", username);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?", role);
            if (token != null) jdbc.update("DELETE FROM app.token_revocation WHERE token_hash=?", TokenBlacklist.tokenHash(JwtUtil.verifyToken(token).jti()));
        }
    }

    @Test
    void exportRangeAndAbortedSocketReleaseRealHttpDownloadLease() throws Exception {
        String role = "SYNTHETIC_EXPORT_HTTP_" + java.util.UUID.randomUUID();
        String username = "synthetic-export-http-" + java.util.UUID.randomUUID();
        String id = java.util.UUID.randomUUID().toString();
        var props = new com.weepwood.imgapi.config.ArchiveExportProperties();
        props.setTempDirectory(directory.resolve("exports").toString());
        props.setMaxConcurrentDownloads(2); props.setMaxConcurrentDownloadsPerUser(2);
        var files = new com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager(props);
        files.initialize();
        var repository = new com.weepwood.imgapi.repository.ArchiveExportJobRepository(jdbc);
        var service = new com.weepwood.imgapi.service.ArchiveExportJobService(
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.ArchiveExportService.class),repository,files,props,Runnable::run, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
        var mode = new DeveloperModeService(settings, false, "127.0.0.1,::1", new ImageDeliveryProperties());
        var login = new LoginInterceptor(users, mode, new DeveloperApiAccessService(settings, mode));
        var tomcat = new Tomcat(); tomcat.setBaseDir(directory.toString()); tomcat.setPort(0);
        var connector = tomcat.getConnector(); connector.setProperty("address","127.0.0.1");
        var context = tomcat.addContext("",directory.toString());
        var mvc = new AnnotationConfigWebApplicationContext(); mvc.register(MvcConfig.class,com.weepwood.imgapi.config.MedicalAuditWebConfig.class);
        var access = new com.weepwood.imgapi.service.impl.AsyncLogServiceImpl(accessLogs);
        mvc.addBeanFactoryPostProcessor(beans -> {
            beans.registerSingleton("loginInterceptor",login);
            beans.registerSingleton("disclosureLog",new com.weepwood.imgapi.interceptors.LogInterceptor(
                    access,
                    new SimpleMeterRegistry(),org.mockito.Mockito.mock(com.weepwood.imgapi.setting.SettingRegistry.class)));
            beans.registerSingleton("medicalAuditAdmissionInterceptor",new com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor(
                    beans.getBeanProvider(com.weepwood.imgapi.audit.MedicalAuditAdmission.class),jdbc,transactionManager));
            beans.registerSingleton("exportController",new com.weepwood.imgapi.controller.ArchiveExportJobController(
                    service,org.mockito.Mockito.mock(com.weepwood.imgapi.service.DeploymentReadinessService.class)));
        });
        var servlet = Tomcat.addServlet(context,"mvc",new DispatcherServlet(mvc));
        servlet.setLoadOnStartup(1); servlet.setAsyncSupported(true); context.addServletMappingDecoded("/","mvc");
        var workers = Executors.newFixedThreadPool(2);
        Path file = directory.resolve("exports").toRealPath().resolve(id+".zip");
        try {
            jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'record:read,record:download')",role,role);
            long actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password,password_version) VALUES (?,'synthetic',?,'active',false,1) RETURNING id",Long.class,username,role);
            byte[] block=new byte[1024*1024]; new java.util.Random(42).nextBytes(block);
            var hash=org.apache.commons.codec.digest.DigestUtils.getSha256Digest();
            try(var out=java.nio.file.Files.newOutputStream(file)) { for(int i=0;i<128;i++){out.write(block);hash.update(block);} }
            String digest=java.util.HexFormat.of().formatHex(hash.digest()); long size=java.nio.file.Files.size(file);
            var job=new com.weepwood.imgapi.entity.ArchiveExportJob(); job.setId(id); job.setOwnerUserId(actor); job.setOwnerUsername(username);
            job.setFormat("ZIP");job.setScope("SELECTED_IMAGES");job.setStatus("PENDING");job.setPlannedCount(1);job.setEstimatedBytes(size);
            repository.insert(job);
            assertThat(repository.markProcessing(id,"synthetic.zip",file.toString(),java.time.LocalDateTime.now().plusHours(1))).isEqualTo(1);
            assertThat(repository.markSuccess(id,size,digest,java.time.LocalDateTime.now())).isEqualTo(1);
            JwtUtil.configure("synthetic-export-http-key-not-used-outside-test-0123456789");
            var session=new AuthSession();session.setId(actor);session.setUsername(username);session.setPasswordVersion(1);session.setStatus("active");
            String token=JwtUtil.getToken(session);
            tomcat.start();int port=connector.getLocalPort();String path="/api/v1/archive-exports/jobs/"+id+"/download";
            var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            Callable<Long> range=()->{
                long start=System.nanoTime();
                var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15))
                        .header("Authorization","Bearer "+token).header("Range","bytes=0-0")
                        .header("If-Range", "\""+digest+"\"").GET().build();
                var response=client.send(request,HttpResponse.BodyHandlers.ofByteArray());
                assertThat(response.statusCode()).isEqualTo(206);
                assertThat(response.body()).containsExactly(block[0]);
                assertThat(response.headers().firstValue("X-Archive-SHA256")).contains(digest);
                assertThat(response.headers().firstValue("Content-Range")).contains("bytes 0-0/"+size);
                long elapsed=(System.nanoTime()-start)/1000000;
                String trace=response.headers().firstValue("X-Request-Id").orElseThrow();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                List<String> phases;
                do {
                    phases=jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? AND actor_id=? ORDER BY phase",String.class,trace,actor);
                    if(phases.size()==2)break;
                    Thread.sleep(10);
                }while(System.nanoTime()<deadline);
                assertThat(phases).containsExactly("INTENT","OUTCOME");
                assertThat(jdbc.queryForObject("SELECT http_status FROM app.medical_audit_event WHERE request_id=? AND phase='OUTCOME'",String.class,trace)).isEqualTo("206");
                return elapsed;
            };
            range.call(); // warm-up
            for(int i=0;i<3;i++) System.out.println("MRR_EXPORT_HTTP_RANGE_128M_MS "+range.call());
            var first=workers.submit(range);var second=workers.submit(range);
            System.out.println("MRR_EXPORT_HTTP_CONCURRENT_128M_MS "+first.get(20,TimeUnit.SECONDS)+" "+second.get(20,TimeUnit.SECONDS));
            assertThat(repository.findById(id).orElseThrow().getDownloadCount()).isEqualTo(6);
            String abortedTrace;
            long aborted;
            try(var socket=new java.net.Socket()) {
                socket.setReceiveBufferSize(4096);socket.setSoTimeout(15000);
                socket.connect(new java.net.InetSocketAddress("127.0.0.1",port),3000);
                socket.getOutputStream().write(("GET "+path+" HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer "+token+"\r\nConnection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                var in=socket.getInputStream();var headers=new java.io.ByteArrayOutputStream();
                int matched=0;byte[] end={13,10,13,10};
                while(matched<4 && headers.size()<16384){int b=in.read();assertThat(b).isNotEqualTo(-1);headers.write(b);matched=b==end[matched]?matched+1:(b==13?1:0);}
                assertThat(headers.toString(java.nio.charset.StandardCharsets.US_ASCII)).startsWith("HTTP/1.1 200");
                abortedTrace = headers.toString(java.nio.charset.StandardCharsets.US_ASCII).lines()
                        .filter(line -> line.toLowerCase(java.util.Locale.ROOT).startsWith("x-request-id:"))
                        .findFirst().orElseThrow().split(":",2)[1].trim();
                assertThat(in.read()).isEqualTo(Byte.toUnsignedInt(block[0]));
                synchronized(files) { assertThat((Integer)ReflectionTestUtils.getField(files,"downloadCount")).isGreaterThan(0); }
                socket.setSoLinger(true,0);aborted=System.nanoTime();
            }
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            int active;
            do { synchronized(files){active=(Integer)ReflectionTestUtils.getField(files,"downloadCount");} if(active==0)break;Thread.sleep(20); } while(System.nanoTime()<deadline);
            assertThat(active).isZero();
            System.out.println("MRR_EXPORT_HTTP_ABORT_RELEASE_MS "+(System.nanoTime()-aborted)/1000000);
            range.call();
            assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("SUCCESS");
            assertThat(repository.findById(id).orElseThrow().getDownloadCount()).isEqualTo(8);
            // A stale validator must return a complete representation, not an appended suffix.
            var base = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                    .timeout(Duration.ofSeconds(30)).header("Authorization","Bearer "+token);
            var full = client.send(base.copy().header("Range","bytes=1-2").header("If-Range","\"stale\"")
                    .GET().build(),HttpResponse.BodyHandlers.ofInputStream());
            try (var body = full.body()) {
                assertThat(full.statusCode()).isEqualTo(200);
                assertThat(full.headers().firstValue("Content-Range")).isEmpty();
                assertThat(org.apache.commons.codec.digest.DigestUtils.sha256Hex(body)).isEqualTo(digest);
            }
            String trace = full.headers().firstValue("X-Request-Id").orElseThrow();
            var head = client.send(base.copy().method("HEAD",HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            var invalid = client.send(base.copy().header("Range","bytes="+size+"-").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertThat(head.statusCode()).isEqualTo(200);
            assertThat(head.body()).isEmpty();
            assertThat(invalid.statusCode()).isEqualTo(416);
            assertThat(invalid.body()).isEmpty();
            assertThat(repository.findById(id).orElseThrow().getDownloadCount()).isEqualTo(9);
            long until = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while (access.pendingCount()<11 && System.nanoTime()<until) Thread.sleep(20);
            access.flushPendingLogs();
            assertThat(access.pendingCount()).isZero();
            assertThat(access.droppedCount()).isZero();
            assertThat(jdbc.queryForList("SELECT observation FROM app.medical_audit_event WHERE request_id=? AND actor_id=? ORDER BY phase",
                    String.class,abortedTrace,actor)).containsExactly("ADMITTED","HTTP_EXCEPTION");
            for (var response : List.of(full,head,invalid)) {
                String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
                assertThat(jdbc.queryForList("SELECT observation FROM app.medical_audit_event WHERE request_id=? AND actor_id=? ORDER BY phase",
                        String.class,requestId,actor)).containsExactly("ADMITTED","HTTP_COMPLETED");
            }
            var descriptions = jdbc.queryForList("""
                    SELECT l.audit_description FROM app.access_log l
                    JOIN app.medical_audit_event m ON m.request_id=l.request_id AND m.phase='OUTCOME'
                    WHERE l.username=? AND m.actor_id=? AND l.audit_action='EXPORT_TRANSFER'
                    AND l.response_status=m.http_status AND l.audit_target<>?
                    """,String.class,username,actor,id);
            assertThat(descriptions).hasSize(9);
            assertThat(descriptions).filteredOn("WRITTEN offset=0 length=1 written=1 count=RECORDED"::equals).hasSize(7);
            assertThat(jdbc.queryForObject("SELECT audit_description FROM app.access_log WHERE request_id=?",String.class,trace))
                    .isEqualTo("WRITTEN offset=0 length="+size+" written="+size+" count=RECORDED");
            String interrupted = jdbc.queryForObject("SELECT audit_description FROM app.access_log WHERE request_id=?",String.class,abortedTrace);
            assertThat(interrupted).matches("INTERRUPTED offset=0 length="+size+" written=[0-9]+ count=RECORDED");
            long written = Long.parseLong(interrupted.split("written=")[1].split(" ")[0]);
            assertThat(written).isBetween(0L,size-1);
            System.out.println("MRR_EXPORT_ABORT_WRITTEN_BYTES "+written);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.access_log WHERE username=?",Integer.class,username)).isEqualTo(11);
            assertThat(files.deleteManagedFile(file.toString())).isTrue();
            assertThat(dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections()).isZero();
        } finally {
            workers.shutdownNow();
            try {tomcat.stop();} finally {tomcat.destroy();mvc.close();}
            jdbc.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS UUID)",id);
            jdbc.update("DELETE FROM app.access_log WHERE username=?",username);
            jdbc.update("DELETE FROM app.medical_audit_event WHERE actor_id IN (SELECT id FROM app.mr_auth_user WHERE username=?)",username);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE username=?",username);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"role", "token"})
    void delegatedRoleRevocationDeniesInFlightHttpWrite(String revoked) throws Exception {
        String role = "SYNTHETIC_HTTP_ROLE_" + java.util.UUID.randomUUID();
        String target = role + "_TARGET";
        String username = "synthetic-http-role-" + java.util.UUID.randomUUID();
        var mode = new DeveloperModeService(settings, false, "127.0.0.1,::1", new ImageDeliveryProperties());
        var login = new LoginInterceptor(users, mode, new DeveloperApiAccessService(settings, mode));
        var blacklist = new TokenBlacklist(jdbc);
        var factory = new org.springframework.transaction.interceptor.TransactionProxyFactoryBean();
        factory.setTransactionManager(transactionManager);
        factory.setTarget(new com.weepwood.imgapi.service.impl.AuthServiceImpl(users, authRoles, org.mockito.Mockito.mock(com.weepwood.imgapi.security.LoginRateLimiter.class), null));
        var attributes = new java.util.Properties();
        attributes.setProperty("updateRole", "PROPAGATION_REQUIRED,-java.lang.Exception");
        factory.setTransactionAttributes(attributes);
        factory.afterPropertiesSet();
        var auth = (com.weepwood.imgapi.service.AuthService) factory.getObject();
        var tomcat = new Tomcat();
        tomcat.setBaseDir(directory.toString());
        tomcat.setPort(0);
        var connector = tomcat.getConnector();
        connector.setProperty("address", "127.0.0.1");
        var context = tomcat.addContext("", directory.toString());
        var mvc = new AnnotationConfigWebApplicationContext();
        mvc.register(MvcConfig.class);
        mvc.addBeanFactoryPostProcessor(beans -> {
            beans.registerSingleton("loginInterceptor", login);
            beans.registerSingleton("userController", new com.weepwood.imgapi.controller.UserController(auth, blacklist));
        });
        var servlet = Tomcat.addServlet(context, "mvc", new DispatcherServlet(mvc));
        servlet.setLoadOnStartup(1);
        context.addServletMappingDecoded("/", "mvc");
        String revokedHash = null;
        try {
            jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'role:manage'), (?,?,'role:read')", role, role, target, target);
            long actor = jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password,password_version) VALUES (?,'synthetic',?,'active',false,1) RETURNING id", Long.class, username, role);
            JwtUtil.configure("synthetic-role-http-test-key-not-used-outside-test-0123456789");
            var session = new AuthSession();
            session.setId(actor); session.setUsername(username); session.setPasswordVersion(1); session.setStatus("active");
            String token = JwtUtil.getToken(session);
            String otherToken = JwtUtil.getToken(session);
            revokedHash = TokenBlacklist.tokenHash(JwtUtil.getJti(token));
            assertThat(JwtUtil.getJti(otherToken)).isNotEqualTo(JwtUtil.getJti(token));
            tomcat.start();
            String base = "http://127.0.0.1:" + connector.getLocalPort() + "/api/v1/auth/roles/" + target;
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            java.util.function.Function<String,HttpRequest> request = description -> HttpRequest.newBuilder(URI.create(base))
                    .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"description\":\"" + description
                            + "\",\"expectedVersion\":\"" + authRoles.findByCode(target).getEditVersion() + "\"}")).build();
            var blankName = HttpRequest.newBuilder(URI.create(base)).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"   \",\"expectedVersion\":\""
                            + authRoles.findByCode(target).getEditVersion() + "\"}")).build();
            assertThat(client.send(blankName, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
            assertThat(authRoles.findByCode(target).getName()).isEqualTo(target);
            var stale = HttpRequest.newBuilder(URI.create(base)).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"description\":\"stale-write\",\"expectedVersion\":\"" + "0".repeat(64) + "\"}")).build();
            var conflict = client.send(stale, HttpResponse.BodyHandlers.ofString());
            assertThat(conflict.statusCode()).isEqualTo(409);
            assertThat(authRoles.findByCode(target).getDescription()).isNotEqualTo("stale-write");
            assertThat(jdbc.queryForObject("select count(*) from app.mr_security_change_audit where target_role_code=? and event_type='ROLE_UPDATED'", Integer.class, target)).isZero();
            var missing = HttpRequest.newBuilder(URI.create(base)).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"description\":\"missing-version\"}")).build();
            assertThat(client.send(missing, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
            String originalVersion = authRoles.findByCode(target).getEditVersion();
            var list = HttpRequest.newBuilder(URI.create(base.substring(0, base.lastIndexOf('/'))))
                    .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + otherToken).GET().build();
            var listed = client.send(list, HttpResponse.BodyHandlers.ofString());
            assertOk(listed);
            assertThat(listed.body()).contains("\"editVersion\":\"" + originalVersion + "\"");
            var competing = HttpRequest.newBuilder(URI.create(base)).timeout(Duration.ofSeconds(8))
                    .header("Authorization", "Bearer " + otherToken).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"permissions\":\"role:manage\",\"expectedVersion\":\""
                            + originalVersion + "\"}")).build();
            var original = request.apply("permitted");
            assertOk(client.send(original, HttpResponse.BodyHandlers.ofString()));
            assertThat(authRoles.findByCode(target).getDescription()).isEqualTo("permitted");
            assertThat(client.send(original, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(409);
            assertThat(client.send(competing, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(409);
            assertThat(authRoles.findByCode(target).getPermissions()).isEqualTo("role:read");
            assertThat(authRoles.findByCode(target).getDescription()).isEqualTo("permitted");
            assertThat(jdbc.queryForObject("select count(*) from app.mr_security_change_audit where target_role_code=? and event_type='ROLE_UPDATED'", Integer.class, target)).isEqualTo(1);
            var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            var response = tx.execute(status -> {
                authRoles.lockAdminRole();
                int blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                if ("role".equals(revoked)) jdbc.update("UPDATE app.mr_auth_role SET permissions='role:read' WHERE code=?", role);
                else blacklist.revoke(JwtUtil.getJti(token), JwtUtil.getExpirationMillis(token));
                var pending = client.sendAsync(request.apply("denied"), HttpResponse.BodyHandlers.ofString());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!pending.isDone() && System.nanoTime() < deadline) {
                    jdbc.execute("select pg_stat_clear_snapshot()");
                    int waiting = jdbc.queryForObject("select count(*) from pg_stat_activity where ? = any(pg_blocking_pids(pid))", Integer.class, blocker);
                    if (waiting > 0) return pending;
                    try { Thread.sleep(25); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt(); throw new RuntimeException(e);
                    }
                }
                throw new AssertionError("HTTP operation did not reach the common lock");
            });
            var denied = response.get(5, TimeUnit.SECONDS);
            assertThat(denied.statusCode()).isEqualTo(403);
            assertThat(denied.body()).contains("当前账号没有操作权限");
            assertThat(authRoles.findByCode(target).getDescription()).isEqualTo("permitted");
            assertThat(client.send(request.apply("denied-again"), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo("role".equals(revoked)?403:401);
            if ("token".equals(revoked)) {
                var other = HttpRequest.newBuilder(URI.create(base)).timeout(Duration.ofSeconds(8))
                        .header("Authorization","Bearer " + otherToken).header("Content-Type","application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString("{\"description\":\"other-session\",\"expectedVersion\":\""
                                + authRoles.findByCode(target).getEditVersion() + "\"}")).build();
                assertOk(client.send(other,HttpResponse.BodyHandlers.ofString()));
                assertThat(authRoles.findByCode(target).getDescription()).isEqualTo("other-session");
            }
        } finally {
            try { tomcat.stop(); } finally { tomcat.destroy(); mvc.close(); }
            if (revokedHash != null) jdbc.update("DELETE FROM app.token_revocation WHERE token_hash=?", revokedHash);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE username=?", username);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code IN (?,?)", role, target);
        }
    }

    @Test
    void authenticationOnlyPairedRoundsKeepDataAndPoolFixed() throws Exception {
        String role = "SYNTHETIC_AUTH_AB";
        String username = "synthetic-auth-ab";
        var blacklist = new TokenBlacklist(jdbc);
        long id = 0;
        var workers = Executors.newFixedThreadPool(8);
        try {
            jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'record:read')",role,role);
            id = jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,display_name,password_hash,role_code,status,must_change_password,password_version) VALUES (?,?,'synthetic',?,'active',false,1) RETURNING id",Long.class,username,username,role);
            final long uid = id;
            String hash = TokenBlacklist.tokenHash("synthetic-ab");
            Runnable a = () -> {
                assertThat(blacklist.isRevokedHash(hash)).isFalse();
                assertThat(users.findSessionById(uid).getPermissions()).contains("record:read");
            };
            Runnable b = () -> {
                var state = users.observeSession(uid,hash);
                assertThat(state.getTokenRevoked()).isFalse();
                assertThat(state.getPermissions()).contains("record:read");
            };
            for (int j=0;j<100;j++) { a.run(); b.run(); }
            var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
            var recording = new jdk.jfr.Recording(jdk.jfr.Configuration.getConfiguration("profile"));
            recording.setMaxSize(32L*1024*1024);
            for(String event:List.of("jdk.InitialEnvironmentVariable","jdk.InitialSystemProperty","jdk.SystemProcess")) recording.disable(event);
            recording.start();
            try {
                for (String variant : List.of("A","B","B","A")) {
                    var sampler = Executors.newSingleThreadScheduledExecutor();
                    var waits = new java.util.concurrent.ConcurrentLinkedQueue<Integer>();
                    sampler.scheduleAtFixedRate(()->waits.add(pool.getThreadsAwaitingConnection()),0,2,TimeUnit.MILLISECONDS);
                    var gate = new CountDownLatch(1);
                    var jobs = new ArrayList<Future<long[]>>();
                    Runnable action = variant.equals("A") ? a : b;
                    for (int w=0;w<8;w++) jobs.add(workers.submit(()->{
                        gate.await();
                        long[] values=new long[250];
                        for(int k=0;k<values.length;k++) {
                            long start=System.nanoTime(); action.run(); values[k]=System.nanoTime()-start;
                        }
                        return values;
                    }));
                    long start=System.nanoTime(); gate.countDown();
                    var times=new ArrayList<Long>();
                    try {
                        for(var job:jobs) for(long value:job.get(20,TimeUnit.SECONDS)) times.add(value);
                    } finally { sampler.shutdownNow(); }
                    double elapsed=(System.nanoTime()-start)/1e9;
                    long[] sorted=times.stream().mapToLong(Long::longValue).sorted().toArray();
                    System.out.printf(Locale.ROOT,"MRR_AUTH_AB %s n=%d rps=%.2f p50=%.3f p95=%.3f p99=%.3f wait_samples=%d wait_nonzero=%d wait_peak=%d%n",
                            variant,sorted.length,sorted.length/elapsed,percentile(sorted,.50),percentile(sorted,.95),percentile(sorted,.99),
                            waits.size(),waits.stream().filter(v->v>0).count(),waits.stream().mapToInt(Integer::intValue).max().orElse(0));
                    assertThat(pool.getActiveConnections()).isZero();
                }
            } finally {
                recording.stop();
                java.nio.file.Path out=java.nio.file.Path.of("target","mrr-auth-ab.jfr");
                recording.dump(out); recording.close();
            }
            // Same mapper query shape, parameters bound; no production token or medical data.
            String query = "EXPLAIN (ANALYZE, BUFFERS) SELECT " + AuthUserMapper.SESSION_COLUMNS +
                ", v.revoked FROM (SELECT EXISTS(SELECT 1 FROM app.token_revocation WHERE token_hash=? AND expires_at>CURRENT_TIMESTAMP) AS revoked) v " +
                "LEFT JOIN app.mr_auth_user u ON u.id=? LEFT JOIN app.mr_auth_role r ON r.code=u.role_code";
            jdbc.queryForList(query,String.class,hash,uid).forEach(line->System.out.println("MRR_AUTH_PLAN "+line));
        } finally {
            workers.shutdownNow();
            if(id>0) jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    private long[] sqlCounts() {
        var row = jdbc.queryForMap("""
                SELECT COALESCE(sum(calls) FILTER (WHERE query LIKE 'SELECT EXISTS(%FROM app.token_revocation%'),0) AS revocation,
                       COALESCE(sum(calls) FILTER (WHERE query LIKE 'select u.id as id,%' AND query LIKE '%from app.token_revocation%'),0) AS user_lookup,
                       COALESCE(sum(calls) FILTER (WHERE query LIKE 'SELECT COUNT(*) FROM mr_scan%'),0) AS scan_count,
                       COALESCE(sum(calls) FILTER (WHERE query LIKE 'SELECT * FROM mr_scan ORDER BY id LIMIT%OFFSET%'),0) AS scan_page,
                       COALESCE(sum(calls) FILTER (WHERE query LIKE 'SELECT * FROM mr_scan WHERE id >%'),0) AS scan_cursor,
                       COALESCE(sum(calls) FILTER (WHERE query LIKE 'SELECT i.id, r.id AS run_id%'),0) AS quality_pinned
                FROM public.pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname=current_database())
                """);
        return java.util.stream.Stream.of("revocation","user_lookup","scan_count","scan_page","scan_cursor","quality_pinned")
                .mapToLong(key -> ((Number)row.get(key)).longValue()).toArray();
    }

    private static double percentile(long[] values, double p) {
        return values[Math.max(0, (int)Math.ceil(values.length*p)-1)]/1e6;
    }

    private static HttpResponse<String> send(HttpClient client, String base, String path, String token, boolean post) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(8))
                .header("Authorization","Bearer "+token);
        return client.send(post ? req.POST(HttpRequest.BodyPublishers.noBody()).build() : req.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertOk(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).containsPattern("\"code\"\\s*:\\s*200");
    }

    @TestConfiguration
    @EnableWebMvc
    static class MvcConfig implements WebMvcConfigurer {
        @Autowired LoginInterceptor login;
        @Autowired(required=false) com.weepwood.imgapi.interceptors.LogInterceptor disclosureLog;
        @Bean GlobalExceptionHandler errors() { return new GlobalExceptionHandler(); }
        @Override public void addInterceptors(InterceptorRegistry registry) {
            if(disclosureLog!=null)registry.addInterceptor(disclosureLog);
            registry.addInterceptor(login);
            registry.addInterceptor(new AuthorizationInterceptor());
        }
    }
}
