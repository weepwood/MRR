package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.Set;

/** Synthetic PG-backed election: the session advisory lock is the live leader fence,
 * the transactionally persisted term is the downstream fencing token.
 * Not a replicated consensus protocol; PG is the single authoritative store.
 */
public final class AuditTermElectionWorker {
    static final int LOCK_NAMESPACE=731289;
    static int lockId(String ledger){return switch(ledger){case "w2"->1;case "medical"->2;default->throw new IllegalArgumentException("ledger");};}
    static void waitFile(Path p)throws Exception{
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(!Files.exists(p)){
            if(System.nanoTime()>deadline)throw new IOException("barrier timeout");
            Thread.sleep(10);
        }
    }
    static void signal(Path p,String value)throws IOException{
        AuditSignedAnchorMock.writeOnce(p,value);
    }
    static boolean tryLeadership(Connection c,String ledger)throws SQLException{
        try(var p=c.prepareStatement("SELECT pg_try_advisory_lock(?,?)")){
            p.setInt(1,LOCK_NAMESPACE);p.setInt(2,lockId(ledger));
            try(var r=p.executeQuery()){r.next();return r.getBoolean(1);}
        }
    }
    static long advance(Connection c,String ledger,String node)throws SQLException{
        try(var p=c.prepareStatement("""
            UPDATE app.mrr_test_election_term SET term=term+1,leader=? WHERE ledger=? RETURNING term
            """)){
            p.setString(1,node);p.setString(2,ledger);
            try(var r=p.executeQuery()){if(!r.next())throw new SQLException("missing term");return r.getLong(1);}
        }
    }
    // Same-row lock serializes downstream acceptance with term changes; no cached authorization.
    static int effect(Connection c,String ledger,String node,long term,String id,String digest)throws SQLException{
        try(var p=c.prepareStatement("""
            INSERT INTO app.mrr_test_election_effect(ledger,operation,term,leader,digest)
            SELECT ledger,?,term,leader,? FROM app.mrr_test_election_term
            WHERE ledger=? AND leader=? AND term=? FOR UPDATE
            ON CONFLICT (ledger,operation) DO NOTHING
            """)){
            p.setString(1,id);p.setString(2,digest);p.setString(3,ledger);p.setString(4,node);p.setLong(5,term);
            return p.executeUpdate();
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=7)throw new IllegalArgumentException("arguments");
        String ledger=args[0],node=args[1],mode=args[2],expectedLab=args[4],digest=args[5];
        Path dir=Path.of(args[3]);long token=Long.parseLong(args[6]);
        String url=System.getenv().getOrDefault("MRR_TEST_POSTGRES_URL","");
        if(!url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/imgapi")
            ||!expectedLab.matches("/(?:private/)?tmp/mrr-it-[^/]+/data")
            ||!node.matches("[a-z0-9-]+")||!digest.matches("[0-9a-f]{64}")
            ||!Set.of("race","before","after","stale","hold").contains(mode))
            throw new IllegalStateException("synthetic lab required");
        lockId(ledger);
        try(Connection c=DriverManager.getConnection(url,System.getenv("MRR_TEST_POSTGRES_USERNAME"),System.getenv("MRR_TEST_POSTGRES_PASSWORD"))){
            try(var s=c.createStatement();var r=s.executeQuery("SHOW data_directory")){
                if(!r.next()||!expectedLab.equals(r.getString(1)))throw new IllegalStateException("wrong lab");
            }
            try(var s=c.createStatement()){s.execute("SET statement_timeout='5s'");s.execute("SET lock_timeout='3s'");}
            if(mode.equals("stale")){
                c.setAutoCommit(false);
                int rows=effect(c,ledger,node,token,"stale-"+token,digest);c.commit();
                if(rows!=0)throw new AssertionError("stale token accepted");
                signal(dir.resolve("result-"+mode+"-"+node),"STALE");return;
            }
            if(mode.equals("race")){
                signal(dir.resolve("ready-"+node),"READY");waitFile(dir.resolve("start"));
            }
            if(!tryLeadership(c,ledger)){
                if(!mode.equals("race"))throw new AssertionError("expected free leadership");
                signal(dir.resolve("result-"+mode+"-"+node),"LOST");return;
            }
            c.setAutoCommit(false);
            long term=advance(c,ledger,node);
            if(effect(c,ledger,node,term,"term-"+term,digest)!=1)throw new AssertionError("effect rejected");
            if(mode.equals("before")){Runtime.getRuntime().halt(41);}
            c.commit();
            if(mode.equals("after")){Runtime.getRuntime().halt(42);}
            signal(dir.resolve("result-"+mode+"-"+node),"WON|"+term);
            waitFile(dir.resolve("release-"+node));
        }
    }
}
