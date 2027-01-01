package com.weepwood.imgapi.service;

import com.weepwood.imgapi.config.OssProperties;
import com.weepwood.imgapi.security.OssCredentialsProvider;
import com.weepwood.imgapi.security.OssCredentialCipher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import org.apache.commons.codec.digest.DigestUtils;
import java.io.ByteArrayInputStream;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OssCapabilityProbeTest {
    private static final String LIVE="medical-archives", TEST="isolated-probe";
    @Test void actualLoopbackListResultIsCachedAndNoWriteIsIssued() throws Exception {
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            requests.incrementAndGet();
            byte[] response="<ListBucketResult xmlns='http://s3.amazonaws.com/doc/2006-03-01/'><Name>medical-archives</Name><Prefix>medical-records/</Prefix><MaxKeys>1</MaxKeys><IsTruncated>false</IsTruncated></ListBucketResult>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if(!"GET".equals(exchange.getRequestMethod())||!exchange.getRequestURI().getPath().equals("/medical-archives")){
                exchange.sendResponseHeaders(400,-1);exchange.close();return;
            }
            exchange.getResponseHeaders().set("Content-Type","application/xml");
            exchange.sendResponseHeaders(200,response.length);
            try(var out=exchange.getResponseBody()){out.write(response);}
        });
        server.start();
        try {
            var provider=mock(OssCredentialsProvider.class);var props=new OssProperties();
            props.setEndpoint("http://127.0.0.1:"+server.getAddress().getPort());props.setBucket(LIVE);props.setRegion("us-east-1");props.setPathStyleAccess(true);
            when(provider.effectiveProperties()).thenReturn(props);
            when(provider.credentials()).thenReturn(new OssCredentialCipher.Credentials("synthetic","synthetic"));
            when(provider.loadedGeneration()).thenReturn(11L);
            var probe=new OssCapabilityProbe(provider,"");
            var first=probe.readinessCheck();assertThat(first.status()).isEqualTo("passed");
            assertThat(probe.readinessCheck()).isEqualTo(first);assertThat(requests.get()).isEqualTo(1);
            when(provider.loadedGeneration()).thenReturn(12L);
            assertThat(probe.readinessCheck().loadedGeneration()).isEqualTo(12L);
            assertThat(requests.get()).isEqualTo(2);
        }finally{server.stop(0);}
    }

    @Test void verificationBindsTargetAndCredentialGeneration(){
        var provider=mock(OssCredentialsProvider.class);var p=new OssProperties();
        p.setEndpoint("https://oss.example.test:9443");p.setBucket(LIVE);p.setRegion("us-east-1");p.setPathStyleAccess(true);
        when(provider.effectiveProperties()).thenReturn(p);when(provider.loadedGeneration()).thenReturn(8L);
        var probe=new OssCapabilityProbe(provider,"");
        String identity="https://oss.example.test:9443|"+LIVE+"|us-east-1|true";
        assertThat(probe.matchesVerifiedTarget(identity,8)).isTrue();
        assertThat(probe.matchesVerifiedTarget(identity,7)).isFalse();
        p.setBucket(TEST);
        assertThat(probe.matchesVerifiedTarget(identity,8)).isFalse();
    }

    @Test void readonlyNeverReadsOrMutatesAnObject(){
        var client=mock(S3Client.class);
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder().build());
        var report=OssCapabilityProbe.execute(client,LIVE,null,7);
        assertThat(report.checks()).hasSize(1);
        assertThat(report.checks().getFirst().status()).isEqualTo("passed");
        assertThat(report.loadedGeneration()).isEqualTo(7);
        verify(client).listObjectsV2(argThat((ListObjectsV2Request r)->LIVE.equals(r.bucket())&&r.maxKeys()==1&&"medical-records/".equals(r.prefix())));
        verifyNoMoreInteractions(client);
    }

    @Test void sameBucketAndUnconfirmedWriteCannotStart(){
        var provider=mock(OssCredentialsProvider.class);
        var properties=new OssProperties();
        properties.setEndpoint("http://127.0.0.1:1");properties.setBucket(LIVE);properties.setRegion("local");
        when(provider.effectiveProperties()).thenReturn(properties);
        when(provider.credentials()).thenReturn(new OssCredentialCipher.Credentials("synthetic","synthetic"));
        var disabled=new OssCapabilityProbe(provider,LIVE);
        assertThat(disabled.settings().writeEnabled()).isFalse();
        assertThatThrownBy(()->disabled.run(true,true)).isInstanceOf(RuntimeException.class);
        var configured=new OssCapabilityProbe(provider,TEST);
        assertThat(configured.settings().writeEnabled()).isTrue();
        assertThatThrownBy(()->configured.run(true,false)).isInstanceOf(RuntimeException.class);
        assertThat(new OssCapabilityProbe(provider,"").settings().writeEnabled()).isFalse();
    }

    @ParameterizedTest @ValueSource(strings={"supported","ignored","unsupported","cleanup_denied","bad_md5_accepted"})
    void isolatedProtocolResultsDoNotOverstateCapabilities(String scenario) throws Exception{
        var client=mock(S3Client.class);
        Map<String,byte[]> objects=new HashMap<>();
        List<PutObjectRequest> puts=new ArrayList<>();
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder().build());
        when(client.putObject(any(PutObjectRequest.class),any(RequestBody.class))).thenAnswer(call->{
            PutObjectRequest request=call.getArgument(0);
            RequestBody body=call.getArgument(1);
            assertThat(request.bucket()).isEqualTo(TEST);
            assertThat(request.key()).startsWith("mrr-capability-probe/");
            puts.add(request);
            byte[] bytes;
            try(var stream=body.contentStreamProvider().newStream()){bytes=stream.readAllBytes();}
            String digest=Base64.getEncoder().encodeToString(DigestUtils.md5(bytes));
            if(!digest.equals(request.contentMD5())&&!"bad_md5_accepted".equals(scenario))
                throw S3Exception.builder().statusCode(400).awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("BadDigest").build()).build();
            if("*".equals(request.ifNoneMatch())&&objects.containsKey(request.key())){
                if("unsupported".equals(scenario))throw S3Exception.builder().statusCode(501).build();
                if(!"ignored".equals(scenario))throw S3Exception.builder().statusCode(412).build();
            }
            objects.put(request.key(),bytes);
            return PutObjectResponse.builder().build();
        });
        when(client.getObject(any(GetObjectRequest.class))).thenAnswer(call->{
            GetObjectRequest request=call.getArgument(0);
            assertThat(request.bucket()).isEqualTo(TEST);
            return new ResponseInputStream<>(GetObjectResponse.builder().build(),new ByteArrayInputStream(objects.get(request.key())));
        });
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(call->{
            DeleteObjectRequest request=call.getArgument(0);
            assertThat(request.bucket()).isEqualTo(TEST);
            assertThat(request.key()).startsWith("mrr-capability-probe/");
            if("cleanup_denied".equals(scenario))throw S3Exception.builder().statusCode(403).build();
            objects.remove(request.key());
            return DeleteObjectResponse.builder().build();
        });
        when(client.headObject(any(HeadObjectRequest.class))).thenAnswer(call->{
            HeadObjectRequest request=call.getArgument(0);
            assertThat(request.bucket()).isEqualTo(TEST);
            if(!objects.containsKey(request.key()))throw S3Exception.builder().statusCode(404).build();
            return HeadObjectResponse.builder().build();
        });
        var report=OssCapabilityProbe.execute(client,LIVE,TEST,0);
        var checks=new HashMap<String,String>();
        report.checks().forEach(c->checks.put(c.id(),c.status()));
        assertThat(checks).containsEntry("list","passed").containsEntry("put","passed").containsEntry("read","passed")
            .containsEntry("md5","bad_md5_accepted".equals(scenario)?"failed":"passed")
            .containsEntry("conditional","ignored".equals(scenario)?"failed":"unsupported".equals(scenario)?"unknown":"passed");
        assertThat(puts).hasSize(3);
        assertThat(puts.getLast().ifNoneMatch()).isEqualTo("*"); // no fallback PUT
        assertThat(report.probePrefix()).startsWith("mrr-capability-probe/");
        assertThat(report.payloadBytes()).isEqualTo(65536);
        if("cleanup_denied".equals(scenario)){
            assertThat(report.cleanup()).isEqualTo("unconfirmed");
            assertThat(objects).isNotEmpty();
        }else{
            assertThat(report.cleanup()).isEqualTo("current_objects_absent");
            assertThat(objects).isEmpty();
        }
    }

    @Test void unknownInitialPutAcknowledgementStillAttemptsCleanupOnlyOfGeneratedKey(){
        var client=mock(S3Client.class);
        when(client.putObject(any(PutObjectRequest.class),any(RequestBody.class))).thenThrow(new IllegalStateException("private endpoint or credential detail"));
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(S3Exception.builder().statusCode(404).build());
        var report=OssCapabilityProbe.execute(client,LIVE,TEST,0);
        assertThat(report.toString()).doesNotContain("private endpoint or credential detail");
        verify(client,times(1)).deleteObject(argThat((DeleteObjectRequest r)->TEST.equals(r.bucket())&&r.key().startsWith(report.probePrefix())));
        verify(client,never()).getObject(any(GetObjectRequest.class));
        assertThat(report.checks()).anyMatch(c->"conditional".equals(c.id())&&"skipped".equals(c.status()));
    }
}
