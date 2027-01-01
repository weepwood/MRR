package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.security.*;
import java.nio.file.*;
import java.util.Objects;

/** Test-only online fence: no offline lease, no cached authorization and no independent writer.
 * All operations and incident transitions linearize on the same authority monitor.
 */
final class AuditRevocationPropagationMock {
    record Snapshot(String ledger,int epoch,String binding,String signature){
        String body(){return "mrr-node-fence-v1|"+ledger+"|"+epoch+"|"+binding;}
    }
    static final class Authority {
        private final String ledger;
        private final AuditKeyRecoveryMock store;
        private final KeyPair approval;
        private Snapshot current;
        Authority(String ledger,AuditKeyRecoveryMock store,KeyPair approval)throws GeneralSecurityException,IOException{
            this.ledger=ledger;this.store=store;this.approval=approval;
            // This mock does not implement authority recovery: existing incident evidence blocks startup.
            if(!Files.notExists(store.revPath(ledger),LinkOption.NOFOLLOW_LINKS)
                ||!Files.notExists(store.recoveryPath(ledger),LinkOption.NOFOLLOW_LINKS))
                throw new IOException("authority recovery required");
            current=issue(1,AuditKeyRecoveryMock.keyId(store.old.initial));
        }
        private Snapshot issue(int epoch,String binding)throws GeneralSecurityException{
            var unsigned=new Snapshot(ledger,epoch,binding,"");
            return new Snapshot(ledger,epoch,binding,AuditSignedAnchorMock.sign(approval.getPrivate(),unsigned.body()));
        }
        synchronized Snapshot snapshot(){return current;}
        synchronized void revoke(AuditKeyRecoveryMock.Revocation cert)throws IOException,GeneralSecurityException{
            if(current.epoch()!=1)throw new IOException("transition rejected");
            var next=issue(2,AuditAnchorFileStore.hash(cert.encoded()));
            store.revoke(ledger,cert);current=next;
        }
        synchronized void recover(AuditKeyRecoveryMock.Recovery cert)throws IOException,GeneralSecurityException{
            if(current.epoch()!=2)throw new IOException("transition rejected");
            var next=issue(3,AuditAnchorFileStore.hash(cert.encoded()));
            store.establish(ledger,cert);current=next;
        }
        synchronized void confirm(Snapshot candidate)throws IOException{
            if(!current.equals(candidate))throw new IOException("stale or foreign epoch");
        }
        synchronized boolean append(Snapshot candidate,AuditSignedAnchorMock.Signed value)throws IOException{
            confirm(candidate);
            return switch(current.epoch()){
                case 1 -> store.old.append(ledger,value);
                case 3 -> store.append(ledger,value);
                default -> throw new IOException("revoked epoch frozen");
            };
        }
    }
    static final class Node {
        private final String ledger;
        private final Authority authority;
        private final PublicKey trust;
        private Snapshot accepted;
        private boolean connected=true;
        Node(String ledger,Authority authority,PublicKey trust){
            this.ledger=ledger;this.authority=authority;this.trust=trust;
        }
        void disconnect(){connected=false;}
        void reconnect(){connected=true;accepted=null;}
        private void online()throws IOException{
            if(!connected)throw new IOException("node isolated");
        }
        void sync()throws IOException{
            online();accept(authority.snapshot());
        }
        void accept(Snapshot snapshot)throws IOException{
            online();
            AuditSignedAnchorMock.verifySignature(trust,snapshot.body(),snapshot.signature());
            if(!ledger.equals(snapshot.ledger()))throw new IOException("foreign ledger");
            authority.confirm(snapshot);
            accepted=snapshot;
        }
        boolean append(AuditSignedAnchorMock.Signed value)throws IOException{
            online();
            if(Objects.isNull(accepted))throw new IOException("sync required");
            return authority.append(accepted,value);
        }
    }
}
