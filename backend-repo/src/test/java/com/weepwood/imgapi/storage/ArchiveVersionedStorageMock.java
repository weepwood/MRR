package com.weepwood.imgapi.storage;

import com.sun.net.httpserver.HttpServer;
import com.weepwood.imgapi.config.ArchiveImageSourceProperties;
import com.weepwood.imgapi.config.OssProperties;
import com.weepwood.imgapi.entity.PathDO;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Test-only immutable-key storage contract. NAS uses local files; OSS uses actual SDK over loopback HTTP. */
public final class ArchiveVersionedStorageMock implements AutoCloseable {
    public enum Kind { NAS, OSS }
    public static final int PREFIX=128*1024;
    final Path nasRoot,ossRoot;
    final NasArchiveImageSource nas;
    final OssObjectReader reader;
    final OssArchiveImageSource oss;
    final HttpServer server;
    final ExecutorService executor;
    final AtomicBoolean nasFault=new AtomicBoolean(),ossFault=new AtomicBoolean();
    final AtomicInteger nasOpens=new AtomicInteger(),ossGets=new AtomicInteger(),nasCuts=new AtomicInteger(),ossCuts=new AtomicInteger();

    public ArchiveVersionedStorageMock(Path root)throws IOException{
        nasRoot=Files.createDirectory(root.resolve("nas-mock"));
        ossRoot=Files.createDirectory(root.resolve("oss-mock"));
        var properties=new ArchiveImageSourceProperties();
        properties.setNasMaxConcurrency(1);properties.setOssMaxConcurrency(1);
        properties.setAcquireTimeout(Duration.ofSeconds(2));
        properties.setNasOpenTimeout(Duration.ofSeconds(2));properties.setNasBodyTimeout(Duration.ofSeconds(2));
        var node=new ArchiveImageSourceProperties.NasNode();node.setRoot(nasRoot.toString());
        properties.setNasNodes(Map.of("synthetic",node));
        nas=new NasArchiveImageSource(properties){
            @Override InputStream openFile(PathDO image)throws IOException{
                nasOpens.incrementAndGet();var real=super.openFile(image);
                if(!nasFault.compareAndSet(true,false))return real;
                return new FilterInputStream(real){
                    int remaining=PREFIX;
                    @Override public int read(byte[] b,int off,int len)throws IOException{
                        if(remaining==0){nasCuts.incrementAndGet();throw new IOException("Synthetic NAS disconnect");}
                        int n=super.read(b,off,Math.min(len,remaining));if(n>0)remaining-=n;return n;
                    }
                    @Override public int read()throws IOException{
                        byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;
                    }
                };
            }
        };
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        executor=Executors.newFixedThreadPool(2);server.setExecutor(executor);
        server.createContext("/synthetic-bucket/",exchange->{
            try(exchange){
                String key=exchange.getRequestURI().getPath().substring("/synthetic-bucket/".length());
                if(!exchange.getRequestMethod().equals("GET")||!key.matches("v[0-9]+-[a-f0-9-]+")){
                    exchange.sendResponseHeaders(404,-1);return;
                }
                ossGets.incrementAndGet();
                Path file=ossRoot.resolve(key);
                if(!Files.isRegularFile(file)){exchange.sendResponseHeaders(404,-1);return;}
                long size=Files.size(file);exchange.sendResponseHeaders(200,size);
                try(var in=Files.newInputStream(file)){
                    if(ossFault.compareAndSet(true,false)){
                        exchange.getResponseBody().write(in.readNBytes(PREFIX));exchange.getResponseBody().flush();
                        ossCuts.incrementAndGet();
                        // Deliberately truncate a real fixed-length HTTP response.
                    }else in.transferTo(exchange.getResponseBody());
                }
            }catch(IOException expected){/* truncated client/server connection */}
        });
        server.start();
        var config=new OssProperties();
        config.setEndpoint("http://127.0.0.1:"+server.getAddress().getPort());config.setBucket("synthetic-bucket");
        config.setRegion("us-east-1");config.setPathStyleAccess(true);
        config.setAccessKeyId("synthetic-test-key");config.setAccessKeySecret("synthetic-test-secret");
        reader=new OssObjectReader(config);oss=new OssArchiveImageSource(reader,properties,config);
    }
    // Test-only ownership inventory. Keep identities even after deletion to forbid key reuse.
    private final Map<String,String> owned=new java.util.HashMap<>();
    private Path objectPath(Kind kind,String key)throws IOException{
        if(!key.matches("v[0-9]+-[a-f0-9-]+"))throw new IOException("Invalid synthetic key");
        return (kind==Kind.NAS?nasRoot:ossRoot).resolve(key);
    }
    private static String fingerprint(Path file)throws IOException{
        var a=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!a.isRegularFile()||a.fileKey()==null)throw new IOException("Unverifiable object identity");
        try{
            return a.fileKey()+":"+a.creationTime()+":"+a.size()+":"+
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    public synchronized void put(Kind kind,String key,byte[] bytes)throws IOException{
        Path file=objectPath(kind,key);
        if(owned.containsKey(kind+":"+key))throw new FileAlreadyExistsException(key);
        Files.write(file,bytes,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
        owned.put(kind+":"+key,fingerprint(file));
    }
    public synchronized java.util.List<String> inventory(Kind kind)throws IOException{
        try(var files=Files.list(kind==Kind.NAS?nasRoot:ossRoot)){
            return files.map(p->p.getFileName().toString()).sorted().toList();
        }
    }
    public synchronized boolean ownedUnchanged(Kind kind,String key)throws IOException{
        String expected=owned.get(kind+":"+key);
        if(expected==null)return false;
        Path file=objectPath(kind,key);
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))return false;
        return expected.equals(fingerprint(file));
    }
    public synchronized boolean missing(Kind kind,String key)throws IOException{
        return Files.notExists(objectPath(kind,key),LinkOption.NOFOLLOW_LINKS);
    }
    public synchronized boolean deleteOwned(Kind kind,String key)throws IOException{
        if(!ownedUnchanged(kind,key))return false;
        Files.delete(objectPath(kind,key));return true;
    }
    public void fault(Kind kind){(kind==Kind.NAS?nasFault:ossFault).set(true);}
    public int opens(Kind kind){return (kind==Kind.NAS?nasOpens:ossGets).get();}
    public int cuts(Kind kind){return (kind==Kind.NAS?nasCuts:ossCuts).get();}
    public long objectCount(Kind kind)throws IOException{
        try(var files=Files.list(kind==Kind.NAS?nasRoot:ossRoot)){return files.count();}
    }
    public InputStream open(Kind kind,String key)throws IOException{
        var path=new PathDO();path.setSourceType(kind.name());path.setSourceNode("synthetic");path.setSourceRef(key);
        return kind==Kind.NAS?nas.open(path):oss.open(path);
    }
    public void assertIdle()throws InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(!idle()&&System.nanoTime()<deadline)Thread.sleep(10);
        if(!idle())throw new AssertionError("Storage permits not released");
    }
    boolean idle(){return nas.runtimeSnapshot().get("inUse").equals(0)&&oss.runtimeSnapshot().get("inUse").equals(0);}
    @Override public void close()throws Exception{
        try{nas.shutdown();}finally{
            try{reader.close();}finally{
                server.stop(0);executor.shutdownNow();
                if(!executor.awaitTermination(5,TimeUnit.SECONDS))throw new IllegalStateException("Mock executor remains");
            }
        }
    }
}
