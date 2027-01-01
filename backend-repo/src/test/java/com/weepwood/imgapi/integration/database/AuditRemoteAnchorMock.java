package com.weepwood.imgapi.integration.database;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Loopback-only remote anchor protocol; distinct test capabilities, no production credentials. */
final class AuditRemoteAnchorMock implements AutoCloseable {
    final AuditAnchorFileStore store;
    final String readToken=UUID.randomUUID().toString(),writeToken=UUID.randomUUID().toString();
    final AtomicBoolean dropAck=new AtomicBoolean();
    final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    HttpServer server;
    ExecutorService pool;
    int port;
    AuditRemoteAnchorMock(Path root)throws IOException{
        store=new AuditAnchorFileStore(root);store.initialize();start();
    }
    void start()throws IOException{
        if(server!=null)throw new IllegalStateException("already running");
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",port),0);
        port=server.getAddress().getPort();pool=Executors.newFixedThreadPool(2);server.setExecutor(pool);
        server.createContext("/anchor/",exchange->{
            try(exchange){
                String ledger=exchange.getRequestURI().getPath().substring("/anchor/".length());
                String method=exchange.getRequestMethod(),token=exchange.getRequestHeaders().getFirst("Authorization");
                if(!Set.of("w2","medical").contains(ledger)){reply(exchange,404,"unknown");return;}
                if(!("GET".equals(method)&&("Bearer "+readToken).equals(token))
                    &&!("POST".equals(method)&&("Bearer "+writeToken).equals(token))){
                    reply(exchange,403,"denied");return;
                }
                if("GET".equals(method)){
                    StringBuilder body=new StringBuilder();
                    for(var point:store.history(ledger))body.append(point.seq()).append('|').append(point.digest()).append('\n');
                    reply(exchange,200,body.toString());return;
                }
                byte[] raw=exchange.getRequestBody().readNBytes(513);
                if(raw.length>512){reply(exchange,400,"invalid");return;}
                try{
                    String[] f=new String(raw,StandardCharsets.UTF_8).split("\\|",-1);
                    if(f.length!=4)throw new IllegalArgumentException("body");
                    var expected=new AuditAnchorFileStore.Point(Long.parseLong(f[0]),f[1]);
                    var next=new AuditAnchorFileStore.Point(Long.parseLong(f[2]),f[3]);
                    boolean inserted=store.append(ledger,expected,next,"none");
                    if(dropAck.compareAndSet(true,false)){return;}
                    reply(exchange,inserted?201:200,inserted?"appended":"replay");
                }catch(IllegalArgumentException malformed){reply(exchange,400,"invalid");}
                 catch(IOException conflict){reply(exchange,409,"conflict");}
            }
        });
        server.start();
    }
    static void reply(com.sun.net.httpserver.HttpExchange exchange,int status,String text)throws IOException{
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
    }
    void stop()throws InterruptedException{
        if(server==null)return;
        server.stop(0);server=null;pool.shutdownNow();
        if(!pool.awaitTermination(5,TimeUnit.SECONDS))throw new AssertionError("remote mock workers remain");
    }
    HttpResponse<String> request(String method,String ledger,String token,String body)throws IOException,InterruptedException{
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/anchor/"+ledger))
            .timeout(Duration.ofSeconds(3));
        if(token!=null)builder.header("Authorization","Bearer "+token);
        return client.send(builder.method(method,body.isEmpty()?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body))
            .build(),HttpResponse.BodyHandlers.ofString());
    }
    List<AuditAnchorFileStore.Point> history(String ledger)throws IOException,InterruptedException{
        var response=request("GET",ledger,readToken,"");
        if(response.statusCode()!=200)throw new IOException("remote read rejected");
        var result=new ArrayList<AuditAnchorFileStore.Point>();
        try{
            for(String line:response.body().lines().toList()){
                String[] f=line.split("\\|",-1);
                if(f.length!=2)throw new IllegalArgumentException("record");
                var p=new AuditAnchorFileStore.Point(Long.parseLong(f[0]),f[1]);
                if(result.isEmpty()?!p.equals(AuditAnchorFileStore.ZERO):p.seq()<=result.getLast().seq())
                    throw new IllegalArgumentException("order");
                result.add(p);
            }
            if(result.isEmpty())throw new IllegalArgumentException("empty");
        }catch(IllegalArgumentException invalid){throw new IOException("remote history invalid",invalid);}
        return List.copyOf(result);
    }
    static String body(AuditAnchorFileStore.Point expected,AuditAnchorFileStore.Point next){
        return expected.seq()+"|"+expected.digest()+"|"+next.seq()+"|"+next.digest();
    }
    int append(String ledger,AuditAnchorFileStore.Point expected,AuditAnchorFileStore.Point next)throws IOException,InterruptedException{
        return request("POST",ledger,writeToken,body(expected,next)).statusCode();
    }
    @Override public void close()throws InterruptedException{stop();}
}
