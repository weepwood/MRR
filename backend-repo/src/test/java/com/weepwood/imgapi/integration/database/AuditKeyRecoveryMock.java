package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

/** Test-only single-incident recovery. Witness and recovery authority are independent of the leaked key.
 * Archived signatures remain evidence, not authority for the new epoch.
 */
final class AuditKeyRecoveryMock {
    record Revocation(String ledger,String oldKey,long trustedSeq,String trustedDigest,
                      String witnessHash,String evidenceHash,String signature){
        String body(){return "mrr-revocation-v1|"+ledger+"|"+oldKey+"|"+trustedSeq+"|"+trustedDigest+"|"+witnessHash+"|"+evidenceHash;}
        String encoded(){return body()+"|"+signature;}
        AuditAnchorFileStore.Point boundary(){return new AuditAnchorFileStore.Point(trustedSeq,trustedDigest);}
    }
    record Recovery(String ledger,String revocationHash,long baseSeq,String baseDigest,String newPublic,String signature){
        String body(){return "mrr-recovery-v1|"+ledger+"|"+revocationHash+"|"+baseSeq+"|"+baseDigest+"|"+newPublic+"|UNCERTAIN_GAP";}
        String encoded(){return body()+"|"+signature;}
        AuditAnchorFileStore.Point base(){return new AuditAnchorFileStore.Point(baseSeq,baseDigest);}
    }
    record Assessment(List<AuditSignedAnchorMock.Signed> trusted,List<AuditSignedAnchorMock.Signed> quarantined){}
    final AuditSignedAnchorMock old,witness;
    final PublicKey authority;
    AuditKeyRecoveryMock(AuditSignedAnchorMock old,AuditSignedAnchorMock witness,PublicKey authority){
        if(Arrays.equals(old.initial.getEncoded(),authority.getEncoded()))throw new IllegalArgumentException("independent recovery authority required");
        this.old=old;this.witness=witness;this.authority=authority;
    }
    static String keyId(PublicKey key){return AuditAnchorFileStore.hash(Base64.getEncoder().encodeToString(key.getEncoded()));}
    static String hash(List<AuditSignedAnchorMock.Signed> rows){
        return AuditAnchorFileStore.hash(String.join("\n",rows.stream().map(AuditSignedAnchorMock.Signed::encoded).toList()));
    }
    Path revPath(String ledger){return old.dir(ledger).resolve("revocation.v1");}
    Path recoveryPath(String ledger){return old.dir(ledger).resolve("recovery.v1");}
    Path newPath(String ledger,long seq){return old.dir(ledger).resolve(AuditAnchorFileStore.fileName(seq)+".recovered");}
    Assessment assess(String ledger)throws IOException{
        // This candidate handles leakage of an unrotated signing root, not multiple compromised epochs.
        if(old.readRotation(ledger)!=null||witness.readRotation(ledger)!=null)throw new IOException("unsupported epoch");
        var trusted=witness.history(ledger);var archive=old.history(ledger);
        if(trusted.isEmpty()||archive.size()<trusted.size()||!archive.subList(0,trusted.size()).equals(trusted))
            throw new IOException("witness mismatch");
        return new Assessment(trusted,List.copyOf(archive.subList(trusted.size(),archive.size())));
    }
    Revocation propose(String ledger,PrivateKey approval)throws IOException,GeneralSecurityException{
        var a=assess(ledger);var boundary=a.trusted().getLast().point();
        var r=new Revocation(ledger,keyId(old.initial),boundary.seq(),boundary.digest(),hash(a.trusted()),hash(old.history(ledger)),"");
        return new Revocation(ledger,r.oldKey(),r.trustedSeq(),r.trustedDigest(),r.witnessHash(),r.evidenceHash(),AuditSignedAnchorMock.sign(approval,r.body()));
    }
    void validateRevocation(String ledger,Revocation r)throws IOException{
        AuditSignedAnchorMock.verifySignature(authority,r.body(),r.signature());
        var a=assess(ledger);
        if(!ledger.equals(r.ledger())||!keyId(old.initial).equals(r.oldKey())||
            !a.trusted().getLast().point().equals(r.boundary())||!hash(a.trusted()).equals(r.witnessHash())||
            !hash(old.history(ledger)).equals(r.evidenceHash()))throw new IOException("revocation evidence mismatch");
    }
    boolean revoke(String ledger,Revocation r)throws IOException{
        try(var channel=FileChannel.open(old.dir(ledger).resolve("writer.lock"),StandardOpenOption.WRITE);var lock=channel.lock()){
            validateRevocation(ledger,r);
            if(Files.exists(revPath(ledger),LinkOption.NOFOLLOW_LINKS)){
                if(readRevocation(ledger).equals(r))return false;
                throw new IOException("revocation immutable");
            }
            AuditSignedAnchorMock.writeOnce(revPath(ledger),r.encoded());return true;
        }
    }
    Revocation readRevocation(String ledger)throws IOException{
        try{
            String text=AuditSignedAnchorMock.readRecord(revPath(ledger));var f=text.split("\\|",-1);
            if(f.length!=8||!f[0].equals("mrr-revocation-v1"))throw new IllegalArgumentException("record");
            var r=new Revocation(f[1],f[2],Long.parseLong(f[3]),f[4],f[5],f[6],f[7]);
            if(!r.encoded().equals(text))throw new IllegalArgumentException("canonical");
            validateRevocation(ledger,r);return r;
        }catch(IllegalArgumentException invalid){throw new IOException("revocation invalid",invalid);}
    }
    Recovery approve(String ledger,AuditAnchorFileStore.Point reviewed,PublicKey next,PrivateKey approval)throws IOException,GeneralSecurityException{
        var r=readRevocation(ledger);
        var c=new Recovery(ledger,AuditAnchorFileStore.hash(r.encoded()),reviewed.seq(),reviewed.digest(),
            Base64.getEncoder().encodeToString(next.getEncoded()),"");
        return new Recovery(ledger,c.revocationHash(),c.baseSeq(),c.baseDigest(),c.newPublic(),AuditSignedAnchorMock.sign(approval,c.body()));
    }
    PublicKey validateRecovery(String ledger,Recovery c)throws IOException{
        var r=readRevocation(ledger);
        AuditSignedAnchorMock.verifySignature(authority,c.body(),c.signature());
        if(!ledger.equals(c.ledger())||!AuditAnchorFileStore.hash(r.encoded()).equals(c.revocationHash())
            ||c.base().seq()<r.boundary().seq()
            ||(c.base().seq()==r.boundary().seq()&&!c.base().equals(r.boundary())))throw new IOException("recovery scope or boundary");
        try{
            var next=KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(c.newPublic())));
            if(Arrays.equals(next.getEncoded(),old.initial.getEncoded())||Arrays.equals(next.getEncoded(),authority.getEncoded()))
                throw new IOException("compromised or authority key reuse");
            return next;
        }catch(GeneralSecurityException|IllegalArgumentException invalid){throw new IOException("new root invalid",invalid);}
    }
    boolean establish(String ledger,Recovery c)throws IOException{
        try(var channel=FileChannel.open(old.dir(ledger).resolve("writer.lock"),StandardOpenOption.WRITE);var lock=channel.lock()){
            validateRecovery(ledger,c);
            if(Files.exists(recoveryPath(ledger),LinkOption.NOFOLLOW_LINKS)){
                if(readRecovery(ledger).equals(c))return false;
                throw new IOException("recovery immutable");
            }
            AuditSignedAnchorMock.writeOnce(recoveryPath(ledger),c.encoded());return true;
        }
    }
    Recovery readRecovery(String ledger)throws IOException{
        try{
            String text=AuditSignedAnchorMock.readRecord(recoveryPath(ledger));var f=text.split("\\|",-1);
            if(f.length!=8||!f[0].equals("mrr-recovery-v1")||!f[6].equals("UNCERTAIN_GAP"))throw new IllegalArgumentException("record");
            var c=new Recovery(f[1],f[2],Long.parseLong(f[3]),f[4],f[5],f[7]);
            if(!c.encoded().equals(text))throw new IllegalArgumentException("canonical");
            validateRecovery(ledger,c);return c;
        }catch(IllegalArgumentException invalid){throw new IOException("recovery invalid",invalid);}
    }
    void checkNew(String ledger,AuditSignedAnchorMock.Signed s,PublicKey key)throws IOException{
        if(!s.ledger().equals(ledger)||!s.keyId().equals("recovery:"+keyId(key))||s.point().seq()<=s.previous().seq())
            throw new IOException("recovery epoch rejected");
        AuditSignedAnchorMock.verifySignature(key,s.body(),s.signature());
    }
    List<AuditSignedAnchorMock.Signed> history(String ledger)throws IOException{
        var c=readRecovery(ledger);var key=validateRecovery(ledger,c);var previous=c.base();
        var result=new ArrayList<AuditSignedAnchorMock.Signed>();
        try(var paths=Files.list(old.dir(ledger))){
            for(var p:paths.filter(x->x.getFileName().toString().endsWith(".recovered")).sorted().toList()){
                var s=AuditSignedAnchorMock.parse(AuditSignedAnchorMock.readRecord(p));checkNew(ledger,s,key);
                if(!s.previous().equals(previous)||!newPath(ledger,s.point().seq()).equals(p))throw new IOException("recovery chain mismatch");
                result.add(s);previous=s.point();
            }
        }
        return List.copyOf(result);
    }
    boolean append(String ledger,AuditSignedAnchorMock.Signed s)throws IOException{
        try(var channel=FileChannel.open(old.dir(ledger).resolve("writer.lock"),StandardOpenOption.WRITE);var lock=channel.lock()){
            var c=readRecovery(ledger);checkNew(ledger,s,validateRecovery(ledger,c));
            var records=history(ledger);
            if(!records.isEmpty()&&records.getLast().equals(s))return false;
            var expected=records.isEmpty()?c.base():records.getLast().point();
            if(!s.previous().equals(expected))throw new IOException("recovery stale");
            AuditSignedAnchorMock.writeOnce(newPath(ledger,s.point().seq()),s.encoded());return true;
        }
    }
}
