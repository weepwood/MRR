package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.util.*;

/** Fixed three-member, deterministic Raft-like safety model. No network, disk or timers.
 * Elections use one vote per term and log freshness; only a current-term majority
 * replication advances commit. Connectivity is symmetric and controlled by the test.
 */
final class AuditQuorumMock {
    record Entry(long term,String operation,AuditAnchorFileStore.Point point){}
    static final class Replica {
        final int id;
        long term;
        Integer vote;
        boolean leader;
        int committed;
        final List<Entry> log=new ArrayList<>();
        Replica(int id){this.id=id;}
        long lastTerm(){return log.isEmpty()?0:log.getLast().term();}
        void observe(long next){
            if(next>term){term=next;vote=null;leader=false;}
        }
        boolean voteFor(Replica candidate,long next){
            if(next<term)return false;
            observe(next);
            boolean fresh=candidate.lastTerm()>lastTerm()||
                (candidate.lastTerm()==lastTerm()&&candidate.log.size()>=log.size());
            if(!fresh||(vote!=null&&vote!=candidate.id))return false;
            vote=candidate.id;return true;
        }
        boolean install(long next,List<Entry> source,int commit){
            if(next<term)return false;
            observe(next);leader=false;
            if(source.size()<committed||!source.subList(0,committed).equals(log.subList(0,committed)))
                return false;
            log.clear();log.addAll(source);
            committed=Math.max(committed,Math.min(commit,log.size()));return true;
        }
        List<Entry> applied(){return List.copyOf(log.subList(0,committed));}
    }
    final List<Replica> replicas=List.of(new Replica(0),new Replica(1),new Replica(2));
    private final boolean[][] links=new boolean[3][3];
    AuditQuorumMock(){heal();}
    void heal(){for(var row:links)Arrays.fill(row,true);}
    void isolate(int id){
        heal();
        for(int other=0;other<3;other++)if(other!=id){links[id][other]=false;links[other][id]=false;}
    }
    void splitAll(){for(int i=0;i<3;i++)for(int j=0;j<3;j++)links[i][j]=i==j;}
    Replica node(int id){return replicas.get(id);}
    boolean elect(int id,long term){
        var candidate=node(id);
        if(term<=candidate.term)return false;
        candidate.observe(term);
        int votes=0;
        for(var peer:replicas)if(links[id][peer.id]&&peer.voteFor(candidate,term))votes++;
        candidate.leader=votes>=2;return candidate.leader;
    }
    private Replica leader(int id,long term)throws IOException{
        var leader=node(id);
        if(!leader.leader||leader.term!=term)throw new IOException("stale leader");
        return leader;
    }
    private int replicate(Replica leader){
        int acknowledgements=1;
        for(var peer:replicas)if(peer!=leader&&links[leader.id][peer.id]){
            if(peer.term>leader.term){leader.observe(peer.term);return 0;}
            if(peer.install(leader.term,List.copyOf(leader.log),leader.committed))acknowledgements++;
        }
        return acknowledgements;
    }
    boolean propose(int id,long term,String operation,AuditAnchorFileStore.Point point,boolean loseAck)throws IOException{
        var leader=leader(id,term);
        var prior=leader.log.stream().filter(e->e.operation().equals(operation)).findFirst();
        if(prior.isPresent()){
            if(!prior.get().point().equals(point))throw new IOException("operation conflict");
            if(leader.applied().contains(prior.get())){
                // Even an idempotent response needs a current-term majority; no offline success.
                if(replicate(leader)<2)throw new IOException("no quorum");
                return false;
            }
            throw new IOException("operation pending");
        }
        if(!leader.log.isEmpty()&&point.seq()<=leader.log.getLast().point().seq())throw new IOException("checkpoint order");
        leader.log.add(new Entry(term,operation,point));
        if(replicate(leader)<2)throw new IOException("no quorum");
        leader.committed=leader.log.size();
        if(loseAck)throw new IOException("commit acknowledgement lost");
        replicate(leader);
        return true;
    }
    void reconcile(int id,long term)throws IOException{
        var leader=leader(id,term);
        if(replicate(leader)<2)throw new IOException("no quorum");
    }
}
