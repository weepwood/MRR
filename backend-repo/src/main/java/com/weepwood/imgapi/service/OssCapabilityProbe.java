package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.OssCredentialsProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.checksums.*;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.s3.model.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.commons.codec.digest.DigestUtils;

/** Explicit, bounded probes against the loaded configuration only. No user-provided endpoint/key. */
@Service
public class OssCapabilityProbe {
    private static final String PREFIX = "mrr-capability-probe/";
    private static final int SIZE = 64 * 1024;
    private final OssCredentialsProvider provider;
    private final String testBucket;
    private final ReentrantLock lock = new ReentrantLock();
    private long lastStarted = -1;
    private record CachedRead(ReadCheck check,long at) {}
    private volatile CachedRead cachedRead;
    public record ReadCheck(String status,String message,String checkedAt,long loadedGeneration) {}
    private static final long READ_TTL=30_000_000_000L;

    /** Shares the bounded read-only request with migration readiness. Never runs write probes. */
    public ReadCheck readinessCheck() {
        var settings=settings();
        if(!settings.configured())return new ReadCheck("failed","运行配置未加载",null,settings.loadedGeneration());
        var cached=cachedRead;
        if(fresh(cached,settings.loadedGeneration()))return cached.check();
        if(!lock.tryLock())return new ReadCheck("unknown","存储检测正在进行，请稍后检查",null,settings.loadedGeneration());
        try{
            cached=cachedRead;
            if(fresh(cached,settings.loadedGeneration()))return cached.check();
            Report report;
            try(S3Client client=newClient()){
                report=execute(client,provider.effectiveProperties().getBucket(),null,settings.loadedGeneration());
            }catch(RuntimeException ex){
                report=new Report("read",Instant.now().toString(),settings.loadedGeneration(),List.of(new Check("client","failed","连接配置或协议异常",0)),"not_applicable",null,0);
            }
            return rememberRead(report);
        }finally{lock.unlock();}
    }
    private boolean fresh(CachedRead cached,long generation){
        return cached!=null&&cached.check().loadedGeneration()==generation&&System.nanoTime()-cached.at()<READ_TTL;
    }
    private ReadCheck rememberRead(Report report){
        Check check=report.checks().stream().filter(c->"list".equals(c.id())).findFirst()
            .orElse(new Check("client","failed","连接配置或协议异常",0));
        var result=new ReadCheck(check.status(),check.message(),report.checkedAt(),report.loadedGeneration());
        cachedRead=new CachedRead(result,System.nanoTime());
        return result;
    }

    public OssCapabilityProbe(OssCredentialsProvider provider,
                              @Value("${mrr.oss.probe.test-bucket:}") String testBucket) {
        this.provider = provider;
        this.testBucket = testBucket == null ? "" : testBucket.trim();
    }

    public record Settings(boolean configured, boolean writeEnabled, long loadedGeneration,
                           boolean conditionalCreate, boolean pathStyleAccess) {}
    public record Check(String id, String status, String message, long elapsedMs) {}
    public record Report(String mode, String checkedAt, long loadedGeneration, List<Check> checks,
                         String cleanup, String probePrefix, int payloadBytes) {}

    public Settings settings() {
        var p = provider.effectiveProperties();
        var c = provider.credentials();
        boolean configured = present(p.getEndpoint()) && present(p.getBucket()) && present(p.getRegion())
                && c != null && present(c.id()) && present(c.secret());
        return new Settings(configured, configured && testBucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                && !testBucket.contains("..") && !testBucket.equalsIgnoreCase(p.getBucket()),
                provider.loadedGeneration(), p.isConditionalCreate(), p.isPathStyleAccess());
    }

    /** No credential material is included. File-based credential rotations still require operator re-attestation. */
    public boolean matchesVerifiedTarget(String identity,long generation){
        var target=com.weepwood.imgapi.security.OssStorageTarget.from(provider.effectiveProperties());
        return target!=null&&generation>=0&&generation==provider.loadedGeneration()
                &&target.verificationIdentity().equals(identity);
    }

    public Report run(boolean write, boolean confirmed) {
        var settings = settings();
        if (!settings.configured()) throw new BusinessException(409, "当前运行配置尚未加载 OSS 凭据");
        if (write && (!confirmed || !settings.writeEnabled()))
            throw new BusinessException(409, "写入检测需要明确确认并配置独立测试 Bucket");
        if (!lock.tryLock()) throw new BusinessException(409, "已有 OSS 检测正在执行");
        try {
            long now = System.nanoTime();
            if (lastStarted != -1 && now-lastStarted < 10_000_000_000L)
                throw new BusinessException(429, "检测过于频繁，请稍后再试");
            lastStarted = now;
            try (S3Client client = newClient()) {
                var report=execute(client, provider.effectiveProperties().getBucket(), write ? testBucket : null,
                        settings.loadedGeneration());
                // A long write probe's initial list observation may already be stale when it ends.
                // Refresh on the next readiness request instead of treating the whole write report as fresh.
                if(write)cachedRead=null;else rememberRead(report);
                return report;
            } catch (RuntimeException ex) {
                var report=new Report(write?"write":"read", Instant.now().toString(),settings.loadedGeneration(),
                    List.of(new Check("client","failed","无法初始化或关闭检测客户端",0)),write?"unknown":"not_applicable",null,0);
                if(write)cachedRead=null;else rememberRead(report);
                return report;
            }
        } finally { lock.unlock(); }
    }

    private S3Client newClient() {
        var p = provider.effectiveProperties();
        var c = provider.credentials();
        String endpoint = p.getEndpoint();
        if (!endpoint.startsWith("http://") && !endpoint.startsWith("https://")) endpoint = "https://" + endpoint;
        return S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.of(p.getRegion()))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(c.id(),c.secret())))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(p.isPathStyleAccess()).build())
            .httpClientBuilder(ApacheHttpClient.builder().connectionTimeout(Duration.ofSeconds(3))
                .socketTimeout(Duration.ofSeconds(5)).maxConnections(2))
            .overrideConfiguration(o -> o.apiCallTimeout(Duration.ofSeconds(8))
                .apiCallAttemptTimeout(Duration.ofSeconds(7))
                .retryPolicy(software.amazon.awssdk.core.retry.RetryPolicy.none()))
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED).build();
    }

    // Package-private protocol boundary: test with fake S3 only.
    static Report execute(S3Client client, String productionBucket, String sandbox, long generation) {
        List<Check> checks = new ArrayList<>();
        String mode = sandbox == null ? "read" : "write";
        long start = System.nanoTime();
        try {
            client.listObjectsV2(ListObjectsV2Request.builder().bucket(productionBucket)
                .prefix("medical-records/").maxKeys(1).build());
            add(checks,"list","passed","正式 Bucket 受管前缀列表请求成功（不读取影像内容）",start);
        } catch (RuntimeException ex) {
            add(checks,"list","failed",reason(ex),start);
        }
        if (sandbox == null) return report(mode,generation,checks,"not_applicable",null,0);
        // Defense in depth: never execute writes in the configured medical bucket.
        if (sandbox.equalsIgnoreCase(productionBucket)) throw new IllegalArgumentException("Test bucket must be separate");
        String root = PREFIX + UUID.randomUUID() + "/";
        String key = root+"payload.bin", invalidKey = root+"invalid-md5.bin";
        List<String> attempted = new ArrayList<>();
        byte[] payload = new byte[SIZE], replacement = new byte[SIZE];
        new Random().nextBytes(payload);
        System.arraycopy(payload,0,replacement,0,SIZE);
        replacement[0] ^= 1;
        String cleanup = "not_needed";
        boolean put = false, read = false;
        try {
            start = System.nanoTime();
            attempted.add(key); // A lost acknowledgement can still leave an object.
            try {
                client.putObject(request(sandbox,key,payload,false,md5(payload)), RequestBody.fromBytes(payload));
                put = true;
                add(checks,"put","passed","独立测试 Bucket 合成对象写入成功",start);
            } catch (RuntimeException ex) { add(checks,"put","failed",reason(ex),start); }
            if (put) {
                start = System.nanoTime();
                try {
                    read = matches(client,sandbox,key,payload);
                    add(checks,"read",read?"passed":"failed",read?"实际回读字节一致":"实际回读字节不一致",start);
                } catch (RuntimeException|java.io.IOException ex) { add(checks,"read","failed",reason(ex),start); }
                start = System.nanoTime();
                attempted.add(invalidKey);
                try {
                    client.putObject(request(sandbox,invalidKey,payload,false,md5(replacement)),RequestBody.fromBytes(payload));
                    add(checks,"md5","failed","服务接受了错误的 Content-MD5，不能确认服务端校验",start);
                } catch (RuntimeException ex) {
                    String code = ex instanceof S3Exception e && e.awsErrorDetails()!=null ? e.awsErrorDetails().errorCode() : "";
                    boolean rejected = "BadDigest".equalsIgnoreCase(code) || "InvalidDigest".equalsIgnoreCase(code);
                    add(checks,"md5",rejected?"passed":"unknown",rejected?"服务明确拒绝错误摘要":"拒绝原因不能证明摘要校验："+reason(ex),start);
                }
                if (read) {
                    start = System.nanoTime();
                    try {
                        client.putObject(request(sandbox,key,replacement,true,md5(replacement)),RequestBody.fromBytes(replacement));
                        add(checks,"conditional","failed","同名条件写入被接受；不能确认防覆盖",start);
                    } catch (S3Exception ex) {
                        if (ex.statusCode()==412) {
                            try {
                                boolean unchanged = matches(client,sandbox,key,payload);
                                add(checks,"conditional",unchanged?"passed":"failed",unchanged?
                                    "返回 412 且原始字节不变（单次顺序测试，非并发认证）":"返回 412 但原始字节已改变",start);
                            } catch (RuntimeException|java.io.IOException failure) { add(checks,"conditional","unknown","无法复核原始字节",start); }
                        } else add(checks,"conditional","unknown","未确认防覆盖："+reason(ex),start);
                    } catch (RuntimeException ex) { add(checks,"conditional","unknown",reason(ex),start); }
                } else add(checks,"conditional","skipped","回读未通过，不执行条件写入",0);
            } else {
                for (String id:List.of("read","md5","conditional")) add(checks,id,"skipped","初始写入未确认",0);
            }
        } finally {
            boolean clean = true;
            start = System.nanoTime();
            for (String attemptedKey : attempted) {
                try {
                    client.deleteObject(DeleteObjectRequest.builder().bucket(sandbox).key(attemptedKey).build());
                    // A successful delete is not proof that old versions were purged.
                    try {
                        client.headObject(HeadObjectRequest.builder().bucket(sandbox).key(attemptedKey).build());
                        clean = false;
                    } catch (S3Exception e) { if (e.statusCode()!=404) clean=false; }
                } catch (RuntimeException ex) { clean=false; }
            }
            cleanup=clean?"current_objects_absent":"unconfirmed";
            add(checks,"cleanup",clean?"passed":"unknown",clean?"测试键当前对象已不可见；版本历史需测试桶生命周期清理":
                "清理结果未确认，请运维检查本次测试前缀",start);
        }
        return report(mode,generation,checks,cleanup,root,SIZE);
    }

    private static boolean present(String text) {return text!=null&&!text.isBlank();}
    private static String md5(byte[] bytes) {return Base64.getEncoder().encodeToString(DigestUtils.md5(bytes));}
    private static PutObjectRequest request(String bucket,String key,byte[] bytes,boolean conditional,String digest) {
        var builder=PutObjectRequest.builder().bucket(bucket).key(key).contentLength((long)bytes.length)
                .contentType("application/octet-stream").contentMD5(digest);
        if(conditional)builder.ifNoneMatch("*");
        return builder.build();
    }
    private static boolean matches(S3Client client,String bucket,String key,byte[] expected)throws java.io.IOException{
        try(var body=client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build())){
            byte[] actual=body.readNBytes(expected.length+1);
            if(actual.length>expected.length)body.abort();
            return Arrays.equals(expected,actual);
        }
    }
    private static String reason(Throwable error){
        if(error instanceof S3Exception e) return "S3 请求未通过（HTTP "+e.statusCode()+"）";
        return "连接、超时或协议响应异常";
    }
    private static void add(List<Check> checks,String id,String status,String message,long start){
        checks.add(new Check(id,status,message,start==0?0:Math.max(0,(System.nanoTime()-start)/1_000_000L)));
    }
    private static Report report(String mode,long generation,List<Check> checks,String cleanup,String prefix,int bytes){
        return new Report(mode,Instant.now().toString(),generation,List.copyOf(checks),cleanup,prefix,bytes);
    }
}
