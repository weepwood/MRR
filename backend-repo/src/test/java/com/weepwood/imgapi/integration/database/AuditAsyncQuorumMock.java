package com.weepwood.imgapi.integration.database;

import java.util.*;

/** Fixed-member test-only message scheduler. Independent directed links, immutable
 * wire snapshots, explicit virtual time, no network or durable consensus claim. */
final class AuditAsyncQuorumMock {
    enum Kind { VOTE, VOTE_ACK, APPEND, APPEND_ACK }
    enum Result { ACCEPTED, DUPLICATE, STALE, REJECTED, DROPPED, DELAYED, COMMITTED, ELECTED }
    record Wire(Kind kind,int from,int to,long term,long round,long lastTerm,int length,
                List<AuditQuorumMock.Entry> log,int commit,boolean ok,long due){}
    static final class Node {
        final int id;
        long term,round,receivedRound;
        Integer vote;
        boolean leader,candidate;
        int committed;
        List<AuditQuorumMock.Entry> log=List.of();
        final Set<Integer> votes=new HashSet<>(),acks=new HashSet<>();
        Node(int id){this.id=id;}
        long lastTerm(){return log.isEmpty()?0:log.getLast().term();}
        List<AuditQuorumMock.Entry> applied(){return List.copyOf(log.subList(0,committed));}
        void observe(long next){
            if(next>term){term=next;vote=null;leader=false;candidate=false;receivedRound=0;votes.clear();acks.clear();}
        }
    }
    final List<Node> nodes=List.of(new Node(0),new Node(1),new Node(2));
    private final boolean[][] links=new boolean[3][3];
    private final List<Wire> queue=new ArrayList<>();
    private long time;
    AuditAsyncQuorumMock(){heal();}
    Node node(int id){return nodes.get(id);}
    void heal(){for(var row:links)Arrays.fill(row,true);}
    void block(int from,int to){links[from][to]=false;}
    void allow(int from,int to){links[from][to]=true;}
    void advance(long ticks){if(ticks<0)throw new IllegalArgumentException("time");time+=ticks;}
    int pending(){return queue.size();}
    Wire take(Kind kind,int from,int to){
        for(int i=0;i<queue.size();i++){
            var w=queue.get(i);
            if(w.kind()==kind&&w.from()==from&&w.to()==to)return queue.remove(i);
        }
        throw new AssertionError("missing message "+kind+" "+from+"->"+to);
    }
    Wire delay(Wire w,long ticks){
        if(ticks<0)throw new IllegalArgumentException("delay");
        return new Wire(w.kind(),w.from(),w.to(),w.term(),w.round(),w.lastTerm(),w.length(),w.log(),w.commit(),w.ok(),time+ticks);
    }
    private void send(Kind kind,Node from,int to,long round,boolean ok){
        queue.add(new Wire(kind,from.id,to,from.term,round,from.lastTerm(),from.log.size(),
            kind==Kind.APPEND?List.copyOf(from.log):List.of(),from.committed,ok,time));
    }
    void election(int id,long term){
        var n=node(id);
        if(term<=n.term)throw new IllegalArgumentException("term not increasing");
        n.observe(term);n.candidate=true;n.vote=id;n.votes.add(id);
        for(var peer:nodes)if(peer.id!=id)send(Kind.VOTE,n,peer.id,0,true);
    }
    void propose(int id,String operation,AuditAnchorFileStore.Point point){
        var n=node(id);
        if(!n.leader)throw new IllegalStateException("not leader");
        if(n.log.stream().anyMatch(e->e.operation().equals(operation)))throw new IllegalArgumentException("duplicate operation");
        if(!n.log.isEmpty()&&point.seq()<=n.log.getLast().point().seq())throw new IllegalArgumentException("checkpoint order");
        var next=new ArrayList<>(n.log);next.add(new AuditQuorumMock.Entry(n.term,operation,point));n.log=List.copyOf(next);
        broadcast(id);
    }
    void broadcast(int id){
        var n=node(id);
        if(!n.leader)throw new IllegalStateException("not leader");
        n.round++;n.acks.clear();n.acks.add(id);
        for(var peer:nodes)if(peer.id!=id)send(Kind.APPEND,n,peer.id,n.round,true);
    }
    Result deliver(Wire w){
        if(w.due()>time)return Result.DELAYED;
        if(!links[w.from()][w.to()])return Result.DROPPED;
        var n=node(w.to());
        if(w.term()<n.term)return Result.STALE;
        n.observe(w.term());
        return switch(w.kind()){
            case VOTE -> {
                boolean fresh=w.lastTerm()>n.lastTerm()||(w.lastTerm()==n.lastTerm()&&w.length()>=n.log.size());
                boolean granted=fresh&&(n.vote==null||n.vote==w.from());
                if(granted)n.vote=w.from();
                send(Kind.VOTE_ACK,n,w.from(),0,granted);
                yield granted?Result.ACCEPTED:Result.REJECTED;
            }
            case VOTE_ACK -> {
                if(!n.candidate||!w.ok())yield Result.REJECTED;
                if(!n.votes.add(w.from()))yield Result.DUPLICATE;
                if(n.votes.size()>=2){n.leader=true;n.candidate=false;yield Result.ELECTED;}
                yield Result.ACCEPTED;
            }
            case APPEND -> {
                if(w.round()<n.receivedRound)yield Result.STALE;
                if(w.round()==n.receivedRound){send(Kind.APPEND_ACK,n,w.from(),w.round(),true);yield Result.DUPLICATE;}
                if(w.log().size()<n.committed||!w.log().subList(0,n.committed).equals(n.applied()))
                    yield Result.REJECTED;
                n.leader=false;n.candidate=false;n.receivedRound=w.round();
                n.log=List.copyOf(w.log());n.committed=Math.max(n.committed,Math.min(w.commit(),n.log.size()));
                send(Kind.APPEND_ACK,n,w.from(),w.round(),true);yield Result.ACCEPTED;
            }
            case APPEND_ACK -> {
                if(!n.leader||w.round()!=n.round||!w.ok())yield Result.STALE;
                if(!n.acks.add(w.from()))yield Result.DUPLICATE;
                if(n.acks.size()>=2&&n.committed<n.log.size()&&n.lastTerm()==n.term){
                    n.committed=n.log.size();yield Result.COMMITTED;
                }
                yield Result.ACCEPTED;
            }
        };
    }
}
