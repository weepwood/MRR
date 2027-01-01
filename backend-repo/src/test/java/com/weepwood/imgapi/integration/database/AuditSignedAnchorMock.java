package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

/** Test-only signed append-only anchor store. Public trust roots are supplied out of band.
 * Hard-link create-only publication models WORM semantics; OS administrator can still alter files.
 * No production registration, no persisted private keys.
 */
final class AuditSignedAnchorMock {
    record Signed(String ledger,String keyId,AuditAnchorFileStore.Point previous,
                  AuditAnchorFileStore.Point point,String signature){
        String body(){return "mrr-signed-anchor-v1|"+ledger+"|"+keyId+"|"+previous.seq()+"|"+previous.digest()+"|"+point.seq()+"|"+point.digest();}
        String encoded(){return body()+"|"+signature;}
    }
    record Rotation(String ledger,AuditAnchorFileStore.Point boundary,String nextPublic,String signature){
        String body(){return "mrr-anchor-rotation-v1|"+ledger+"|k1|k2|"+boundary.seq()+"|"+boundary.digest()+"|"+nextPublic;}
        String encoded(){return body()+"|"+signature;}
    }
    final Path root;
    final PublicKey initial,authority;
    AuditSignedAnchorMock(Path root,PublicKey initial,PublicKey authority){
        this.root=root;this.initial=initial;this.authority=authority;
    }
    static KeyPair keys()throws GeneralSecurityException{return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();}
    static String sign(PrivateKey key,String body)throws GeneralSecurityException{
        var s=Signature.getInstance("Ed25519");s.initSign(key);s.update(body.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }
    static void verifySignature(PublicKey key,String body,String signature)throws IOException{
        try{
            var s=Signature.getInstance("Ed25519");s.initVerify(key);s.update(body.getBytes(StandardCharsets.UTF_8));
            if(!s.verify(Base64.getDecoder().decode(signature)))throw new IOException("signature rejected");
        }catch(GeneralSecurityException|IllegalArgumentException e){throw new IOException("signature rejected",e);}
    }
    static Signed signed(String ledger,String keyId,AuditAnchorFileStore.Point previous,
                         AuditAnchorFileStore.Point point,PrivateKey key)throws GeneralSecurityException{
        var unsigned=new Signed(ledger,keyId,previous,point,"");
        return new Signed(ledger,keyId,previous,point,sign(key,unsigned.body()));
    }
    static Rotation rotation(String ledger,AuditAnchorFileStore.Point boundary,PublicKey next,PrivateKey authority)throws GeneralSecurityException{
        var unsigned=new Rotation(ledger,boundary,Base64.getEncoder().encodeToString(next.getEncoded()),"");
        return new Rotation(ledger,boundary,unsigned.nextPublic(),sign(authority,unsigned.body()));
    }
    Path dir(String ledger){
        if(!Set.of("w2","medical").contains(ledger))throw new IllegalArgumentException("ledger");
        return root.resolve(ledger);
    }
    Path checkpointPath(String ledger,long seq){return dir(ledger).resolve(AuditAnchorFileStore.fileName(seq));}
    Path rotationPath(String ledger){return dir(ledger).resolve("rotation.v2");}
    void initialize()throws IOException{
        Files.createDirectory(root);
        for(String ledger:List.of("w2","medical")){
            var d=Files.createDirectory(dir(ledger));Files.createFile(d.resolve("writer.lock"));
            AuditAnchorFileStore.forceDirectory(d);
        }
        AuditAnchorFileStore.forceDirectory(root);AuditAnchorFileStore.forceDirectory(root.getParent());
    }
    // Package-private primitive so tests can attempt real duplicate filesystem publication.
    static void writeOnce(Path target,String contents)throws IOException{
        var d=target.getParent();var tmp=Files.createTempFile(d,"staging-",".tmp");
        try{
            try(var out=FileChannel.open(tmp,StandardOpenOption.WRITE)){
                var data=ByteBuffer.wrap(contents.getBytes(StandardCharsets.UTF_8));
                while(data.hasRemaining())out.write(data);out.force(true);
            }
            Files.createLink(target,tmp);AuditAnchorFileStore.forceDirectory(d);
        }finally{Files.deleteIfExists(tmp);AuditAnchorFileStore.forceDirectory(d);}
    }
    static String readRecord(Path p)throws IOException{
        if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.size(p)>4096)throw new IOException("invalid record");
        return Files.readString(p,StandardCharsets.UTF_8);
    }
    static Signed parse(String text)throws IOException{
        try{
            var f=text.split("\\|",-1);
            if(f.length!=8||!f[0].equals("mrr-signed-anchor-v1"))throw new IllegalArgumentException("record");
            var s=new Signed(f[1],f[2],new AuditAnchorFileStore.Point(Long.parseLong(f[3]),f[4]),
                new AuditAnchorFileStore.Point(Long.parseLong(f[5]),f[6]),f[7]);
            if(!s.encoded().equals(text))throw new IllegalArgumentException("canonical record");
            return s;
        }catch(IllegalArgumentException e){throw new IOException("invalid checkpoint",e);}
    }
    Rotation readRotation(String ledger)throws IOException{
        var file=rotationPath(ledger);
        if(Files.notExists(file,LinkOption.NOFOLLOW_LINKS))return null;
        try{
            String text=readRecord(file);var f=text.split("\\|",-1);
            if(f.length!=8||!f[0].equals("mrr-anchor-rotation-v1")||!f[2].equals("k1")||!f[3].equals("k2"))
                throw new IllegalArgumentException("rotation");
            var r=new Rotation(f[1],new AuditAnchorFileStore.Point(Long.parseLong(f[4]),f[5]),f[6],f[7]);
            if(!r.ledger().equals(ledger)||!r.encoded().equals(text))throw new IllegalArgumentException("rotation scope");
            verifySignature(authority,r.body(),r.signature());newKey(r);return r;
        }catch(IllegalArgumentException e){throw new IOException("invalid rotation",e);}
    }
    PublicKey newKey(Rotation r)throws IOException{
        try{
            var key=KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(r.nextPublic())));
            if(Arrays.equals(key.getEncoded(),initial.getEncoded())||Arrays.equals(key.getEncoded(),authority.getEncoded()))
                throw new IOException("rotation key must differ");
            return key;
        }catch(GeneralSecurityException|IllegalArgumentException e){throw new IOException("invalid rotation key",e);}
    }
    void verifyRecord(String ledger,Signed s,Rotation r)throws IOException{
        if(!s.ledger().equals(ledger)||s.point().seq()<=s.previous().seq())throw new IOException("checkpoint scope/order");
        boolean rotated=r!=null&&s.point().seq()>r.boundary().seq();
        if(!s.keyId().equals(rotated?"k2":"k1"))throw new IOException("signing epoch rejected");
        verifySignature(rotated?newKey(r):initial,s.body(),s.signature());
    }
    List<Signed> history(String ledger)throws IOException{
        var r=readRotation(ledger);List<Path> paths;
        try(var files=Files.list(dir(ledger))){
            paths=files.filter(p->p.getFileName().toString().endsWith(".anchor")).sorted().toList();
        }
        var result=new ArrayList<Signed>();var previous=AuditAnchorFileStore.ZERO;
        for(var path:paths){
            var s=parse(readRecord(path));verifyRecord(ledger,s,r);
            if(!s.previous().equals(previous)||!path.equals(checkpointPath(ledger,s.point().seq())))throw new IOException("checkpoint continuity");
            result.add(s);previous=s.point();
        }
        if(r!=null&&result.stream().noneMatch(s->s.point().equals(r.boundary())))throw new IOException("rotation boundary missing");
        return List.copyOf(result);
    }
    void requireNotRevoked(String ledger)throws IOException{
        if(!Files.notExists(dir(ledger).resolve("revocation.v1"),LinkOption.NOFOLLOW_LINKS)
            ||!Files.notExists(dir(ledger).resolve("recovery.v1"),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("signing key revoked");
    }
    boolean append(String ledger,Signed s)throws IOException{
        try(var channel=FileChannel.open(dir(ledger).resolve("writer.lock"),StandardOpenOption.WRITE);var lock=channel.lock()){
            requireNotRevoked(ledger);
            var records=history(ledger);var r=readRotation(ledger);
            verifyRecord(ledger,s,r);
            if(!records.isEmpty()&&records.getLast().equals(s))return false;
            var expected=records.isEmpty()?AuditAnchorFileStore.ZERO:records.getLast().point();
            if(!s.previous().equals(expected))throw new IOException("stale checkpoint");
            writeOnce(checkpointPath(ledger,s.point().seq()),s.encoded());return true;
        }
    }
    boolean rotate(String ledger,Rotation r)throws IOException{
        try(var channel=FileChannel.open(dir(ledger).resolve("writer.lock"),StandardOpenOption.WRITE);var lock=channel.lock()){
            requireNotRevoked(ledger);
            if(!r.ledger().equals(ledger))throw new IOException("rotation scope");
            verifySignature(authority,r.body(),r.signature());newKey(r);
            var old=readRotation(ledger);var records=history(ledger);
            if(old!=null){if(old.equals(r))return false;throw new IOException("rotation immutable");}
            if(records.isEmpty()||!records.getLast().point().equals(r.boundary()))throw new IOException("rotation boundary");
            writeOnce(rotationPath(ledger),r.encoded());return true;
        }
    }
}
