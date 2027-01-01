package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Test-only independent file checkpoint store. No database connection or production registration.
 * Trust boundary is this isolated directory and its writer, not a same-host privileged administrator.
 */
final class AuditAnchorFileStore {
    record Point(long seq,String digest){
        Point{
            if(seq<0||!digest.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("invalid point");
        }
    }
    static final Point ZERO=new Point(0,"0".repeat(64));
    final Path root;
    AuditAnchorFileStore(Path root){this.root=root;}
    Path directory(String ledger){
        if(!Set.of("w2","medical").contains(ledger))throw new IllegalArgumentException("ledger");
        return root.resolve(ledger);
    }
    static String hash(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static void forceDirectory(Path directory)throws IOException{
        try(var channel=FileChannel.open(directory,StandardOpenOption.READ)){channel.force(true);}
    }
    static String fileName(long seq){return String.format(Locale.ROOT,"%020d.anchor",seq);}
    static String payload(String ledger,Point previous,Point point){
        return String.join("|","mrr-anchor-v1",ledger,Long.toString(previous.seq()),previous.digest(),Long.toString(point.seq()),point.digest());
    }
    void initialize()throws IOException{
        Files.createDirectory(root);
        for(String ledger:List.of("w2","medical")){
            var dir=Files.createDirectory(directory(ledger));
            Files.createFile(dir.resolve("writer.lock"));
            persist(dir,ledger,ZERO,ZERO,"none");
        }
        forceDirectory(root);forceDirectory(root.getParent());
    }
    List<Point> history(String ledger)throws IOException{
        var dir=directory(ledger);
        List<Path> files;
        try(var stream=Files.list(dir)){
            files=stream.filter(p->p.getFileName().toString().endsWith(".anchor")).sorted().toList();
        }
        if(files.isEmpty()||!files.getFirst().getFileName().toString().equals(fileName(0)))throw new IOException("missing genesis");
        var points=new ArrayList<Point>();Point prior=ZERO;
        for(Path file:files){
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw new IOException("invalid anchor file");
            String[] parts=Files.readString(file,StandardCharsets.UTF_8).split("\\|",-1);
            try{
                if(parts.length!=7)throw new IOException("invalid anchor record");
                Point previous=new Point(Long.parseLong(parts[2]),parts[3]),point=new Point(Long.parseLong(parts[4]),parts[5]);
                String expected=payload(ledger,previous,point);
                if(!String.join("|",Arrays.copyOf(parts,6)).equals(expected)||!hash(expected).equals(parts[6])
                    ||!previous.equals(prior)||!file.getFileName().toString().equals(fileName(point.seq()))
                    ||(points.isEmpty()?!point.equals(ZERO):point.seq()<=prior.seq()))
                    throw new IOException("invalid anchor continuity");
                points.add(point);prior=point;
            }catch(IllegalArgumentException e){throw new IOException("invalid anchor record",e);}
        }
        return List.copyOf(points);
    }
    Point latest(String ledger)throws IOException{return history(ledger).getLast();}
    boolean append(String ledger,Point expected,Point next,String fault)throws IOException{
        Path dir=directory(ledger);
        try(var channel=FileChannel.open(dir.resolve("writer.lock"),StandardOpenOption.WRITE);var lock=channel.lock()){
            Point current=latest(ledger);
            if(current.equals(next))return false;
            if(!current.equals(expected)||next.seq()<=current.seq())throw new IOException("stale or conflicting checkpoint");
            persist(dir,ledger,current,next,fault);return true;
        }
    }
    private void persist(Path dir,String ledger,Point previous,Point point,String fault)throws IOException{
        String body=payload(ledger,previous,point);
        byte[] data=(body+"|"+hash(body)).getBytes(StandardCharsets.UTF_8);
        Path temporary=Files.createTempFile(dir,"staging-",".tmp");
        try{
            try(var output=FileChannel.open(temporary,StandardOpenOption.WRITE)){
                var buffer=ByteBuffer.wrap(data);
                while(buffer.hasRemaining())output.write(buffer);
                output.force(true);
            }
            if(fault.equals("before"))Runtime.getRuntime().halt(71);
            // Atomic no-replace publication on the isolated local filesystem.
            Files.createLink(dir.resolve(fileName(point.seq())),temporary);
            forceDirectory(dir);
            if(fault.equals("after"))Runtime.getRuntime().halt(72);
        }finally{
            Files.deleteIfExists(temporary);forceDirectory(dir);
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=7||!Set.of("before","after","none").contains(args[6]))throw new IllegalArgumentException("worker args");
        var store=new AuditAnchorFileStore(Path.of(args[0]));
        boolean inserted=store.append(args[1],new Point(Long.parseLong(args[2]),args[3]),
            new Point(Long.parseLong(args[4]),args[5]),args[6]);
        System.out.println(inserted?"ANCHORED":"REPLAY");
    }
}
