package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Test-only mutual proof of possession and fenced leader handoff. Not a TLS implementation.
 * Shared coordinator is assumed linearizable and surviving; no election or quorum is simulated.
 */
final class AuditNodeIdentityMock {
    record Cert(String id,String role,String ledger,PublicKey key,long from,long until,String signature){
        String body(){return "mrr-node-cert-v1|"+id+"|"+role+"|"+ledger+"|"+AuditKeyRecoveryMock.keyId(key)+"|"+from+"|"+until;}
    }
    static Cert issue(String id,String role,String ledger,PublicKey key,long from,long until,PrivateKey ca)throws GeneralSecurityException{
        var c=new Cert(id,role,ledger,key,from,until,"");
        return new Cert(id,role,ledger,key,from,until,AuditSignedAnchorMock.sign(ca,c.body()));
    }
    record Endpoint(String id,long term){}
    record Hello(Endpoint endpoint,Cert client,Cert server,String nonce,int epoch,String payloadHash,String proof){
        String body(){return "mrr-node-session-v1|"+endpoint.id()+"|"+endpoint.term()+"|"+epoch+"|"+nonce+"|"+client.body()+"|"+server.body()+"|"+payloadHash;}
        String clientBody(){return "client|"+body()+"|"+proof;}
    }
    private final String ledger;
    private final PublicKey ca;
    private final Map<String,Cert> allowed;
    private final Map<String,PrivateKey> serverKeys;
    private final Set<String> revoked=new HashSet<>();
    private final AuditKeyRecoveryMock store;
    private Endpoint active;
    private long term=1;
    private int floor=1;
    private long now=100;
    private Hello pending;
    AuditNodeIdentityMock(String ledger,PublicKey ca,Map<String,Cert> allowed,Map<String,PrivateKey> serverKeys,
                          AuditKeyRecoveryMock store,String initial)throws IOException{
        this.ledger=ledger;this.ca=ca;this.allowed=Map.copyOf(allowed);this.serverKeys=Map.copyOf(serverKeys);this.store=store;
        if(epoch()!=1)throw new IOException("initial state not fresh");
        validate(initial,"server",allowed.get(initial));active=new Endpoint(initial,term);
    }
    private void validate(String claimed,String role,Cert c)throws IOException{
        if(c==null)throw new IOException("certificate required");
        AuditSignedAnchorMock.verifySignature(ca,c.body(),c.signature());
        if(!claimed.equals(c.id())||!role.equals(c.role())||!ledger.equals(c.ledger()))throw new IOException("identity scope");
        if(now<c.from()||now>=c.until())throw new IOException("certificate time");
        if(!c.equals(allowed.get(claimed))||revoked.contains(claimed))throw new IOException("identity not allowed");
    }
    private int epoch()throws IOException{
        boolean r=!Files.notExists(store.revPath(ledger),LinkOption.NOFOLLOW_LINKS);
        boolean c=!Files.notExists(store.recoveryPath(ledger),LinkOption.NOFOLLOW_LINKS);
        if(c){store.history(ledger);return 3;}
        if(r){store.readRevocation(ledger);return 2;}
        store.old.history(ledger);return 1;
    }
    private int currentEpoch()throws IOException{
        int e=epoch();if(e!=floor)throw new IOException("incident state mismatch");return e;
    }
    synchronized Endpoint active(){return active;}
    private void leader(Endpoint ep)throws IOException{
        if(active==null||!active.equals(ep))throw new IOException("leader fenced");
        validate(ep.id(),"server",allowed.get(ep.id()));
    }
    synchronized void fail(Endpoint ep)throws IOException{
        leader(ep);active=null;pending=null;
    }
    synchronized Endpoint promote(String id)throws IOException{
        if(active!=null)throw new IOException("leader still active");
        validate(id,"server",allowed.get(id));currentEpoch();
        active=new Endpoint(id,++term);return active;
    }
    synchronized void revokeSigning(Endpoint ep,AuditKeyRecoveryMock.Revocation cert)throws IOException{
        leader(ep);if(currentEpoch()!=1)throw new IOException("transition rejected");
        store.revoke(ledger,cert);floor=2;pending=null;
    }
    synchronized void recoverSigning(Endpoint ep,AuditKeyRecoveryMock.Recovery cert)throws IOException{
        leader(ep);if(currentEpoch()!=2)throw new IOException("transition rejected");
        store.establish(ledger,cert);floor=3;pending=null;
    }
    synchronized void revokeNode(String id){revoked.add(id);}
    synchronized void advanceClock(long value){if(value<now)throw new IllegalArgumentException("clock rollback");now=value;}
    synchronized Hello begin(Endpoint ep,String claimed,Cert client,AuditSignedAnchorMock.Signed value)throws IOException,GeneralSecurityException{
        leader(ep);validate(claimed,"client",client);
        var server=allowed.get(ep.id());
        var unsigned=new Hello(ep,client,server,UUID.randomUUID().toString(),currentEpoch(),AuditAnchorFileStore.hash(value.encoded()),"");
        var hello=new Hello(ep,client,server,unsigned.nonce(),unsigned.epoch(),unsigned.payloadHash(),
            AuditSignedAnchorMock.sign(serverKeys.get(ep.id()),"server|"+unsigned.body()));
        pending=hello;return hello;
    }
    synchronized String clientProof(Hello hello,Endpoint expected,PrivateKey key)throws IOException,GeneralSecurityException{
        if(!expected.equals(hello.endpoint()))throw new IOException("unexpected server");
        validate(expected.id(),"server",hello.server());
        AuditSignedAnchorMock.verifySignature(hello.server().key(),"server|"+hello.body(),hello.proof());
        return AuditSignedAnchorMock.sign(key,hello.clientBody());
    }
    synchronized boolean finish(Hello hello,String proof,AuditSignedAnchorMock.Signed value)throws IOException{
        leader(hello.endpoint());
        if(!hello.equals(pending))throw new IOException("session not current");
        pending=null;
        validate(hello.client().id(),"client",hello.client());
        if(!hello.payloadHash().equals(AuditAnchorFileStore.hash(value.encoded())))throw new IOException("payload mismatch");
        AuditSignedAnchorMock.verifySignature(hello.client().key(),hello.clientBody(),proof);
        int e=currentEpoch();if(hello.epoch()!=e)throw new IOException("epoch changed");
        return switch(e){
            case 1 -> store.old.append(ledger,value);
            case 3 -> store.append(ledger,value);
            default -> throw new IOException("revoked epoch frozen");
        };
    }
    boolean request(Endpoint ep,Cert client,PrivateKey key,AuditSignedAnchorMock.Signed value)throws IOException,GeneralSecurityException{
        var hello=begin(ep,client.id(),client,value);
        return finish(hello,clientProof(hello,ep,key),value);
    }
}
