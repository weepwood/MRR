package com.zjcxph.imgapi.integration.database;

import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.UUID;

/** Separate JVM; raw synthetic file handle, not an HTTP or production consumer. */
public final class ArchiveDrainWorker {
    public static void main(String[] args) throws Exception {
        String url=System.getenv("MRR_TEST_POSTGRES_URL");
        if((args.length!=6 && args.length!=7) || url==null || !url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/imgapi"))
            throw new IllegalStateException("Synthetic lab required");
        UUID lease=UUID.fromString(args[0]);
        long master=Long.parseLong(args[1]), generation=Long.parseLong(args[2]);
        String scope=args[3], owner=args[4];
        Path file=Path.of(args[5]).toRealPath();
        if(!file.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()) || !file.getFileName().toString().equals("synthetic-drain.bin"))
            throw new IllegalStateException("Synthetic file required");
        Path control=args.length==7?Path.of(args[6]):null;
        if(control!=null&&!control.toRealPath().startsWith(file.getParent()))
            throw new IllegalStateException("Synthetic control directory required");
        InputStream handle=null;
        try {
            try(Connection c=connect(url)) {
                c.setAutoCommit(false);
                try(var s=c.createStatement()){
                    for(String table:java.util.List.of("mr_archive","mr_archive_box_record","mr_patient","mr_scan","mr_statistics"))
                        s.execute("LOCK TABLE app."+table+" IN SHARE ROW EXCLUSIVE MODE");
                }
                try(var p=c.prepareStatement("""
                    INSERT INTO app.mrr_test_ld_token
                    SELECT ?,s.id,s.generation,?,'EXTERNAL_IMAGE','OPEN',?
                    FROM app.mrr_test_master_state s WHERE s.id=? AND s.generation=? AND s.status='ACTIVE'
                    AND NOT EXISTS(SELECT 1 FROM app.mrr_test_external_drain d WHERE d.master_id=s.id)
                    """)){
                    p.setObject(1,lease);p.setString(2,scope);p.setString(3,owner);p.setLong(4,master);p.setLong(5,generation);
                    if(p.executeUpdate()!=1){c.rollback();System.out.println("DENIED");return;}
                }
                handle=Files.newInputStream(file); // Only after admission; before commit.
                c.commit();
            }catch(SQLException unavailable){
                if(unavailable.getSQLState()!=null&&unavailable.getSQLState().startsWith("08"))
                    System.out.println("ADMISSION_CONNECTION_UNAVAILABLE");
                throw unavailable;
            }
            // DB connection is already closed: loss of DB session does not prove the file is closed.
            System.out.println("OPEN "+ProcessHandle.current().pid());System.out.flush();
            int command=control==null?System.in.read():awaitCommand(control.resolve("close"));
            if(command!='c'&&command!='a')throw new IllegalStateException("Unknown command");
            if(handle.read()!=37)throw new AssertionError("Unexpected fixture");
            handle.close();
            try{finish(url,lease,owner);}
            catch(SQLException unavailable){
                if(control==null||unavailable.getSQLState()==null||!unavailable.getSQLState().startsWith("08"))throw unavailable;
                System.out.println("CLOSE_UNCONFIRMED");System.out.flush();
                if(awaitCommand(control.resolve("retry"))!='c')throw new IllegalStateException("Unknown retry");
                finish(url,lease,owner);
            }
            if(command=='a')Runtime.getRuntime().halt(42);
            System.out.println("DONE");
        }finally{if(handle!=null)handle.close();}
    }
    static int awaitCommand(Path marker)throws Exception{
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
        while(System.nanoTime()<deadline){
            if(Files.exists(marker))return Files.readString(marker).charAt(0);
            Thread.sleep(25);
        }
        throw new IllegalStateException("Control deadline");
    }
    static void finish(String url,UUID lease,String owner)throws Exception{
        try(Connection c=connect(url);var p=c.prepareStatement("""
            UPDATE app.mrr_test_ld_token SET state='DONE'
            WHERE id=? AND artifact=? AND state='OPEN'
            """)){
            p.setObject(1,lease);p.setString(2,owner);
            if(p.executeUpdate()!=1)throw new AssertionError("Lease CAS");
        }
    }
    static Connection connect(String url)throws Exception{
        Connection c=DriverManager.getConnection(url,System.getenv("MRR_TEST_POSTGRES_USERNAME"),System.getenv("MRR_TEST_POSTGRES_PASSWORD"));
        try(var s=c.createStatement();var r=s.executeQuery("SHOW data_directory")){
            if(!r.next()||!r.getString(1).matches("/(?:private/)?tmp/mrr-it-[^/]+/data")
                ||!Path.of(r.getString(1)).toRealPath().equals(Path.of(System.getenv("MRR_DRAIN_LAB")).toRealPath()))
                throw new IllegalStateException("Wrong lab");
        }catch(Exception e){c.close();throw e;}
        try(var s=c.createStatement()){s.execute("SET statement_timeout='5s'");s.execute("SET lock_timeout='3s'");}
        return c;
    }
}
