package com.weepwood.imgapi.integration.database;

import java.nio.file.*;
import java.util.*;
import java.sql.*;

/** Test-only supervisor. Recovery observes durable state; absence of a supervisor never authorizes cancellation. */
public final class ArchiveDrainSupervisor {
    public static void main(String[] args)throws Exception{
        String url=System.getenv("MRR_TEST_POSTGRES_URL");
        if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/imgapi")||args.length<2)
            throw new IllegalStateException("Synthetic lab required");
        Path control=Path.of(args[1]).toRealPath();
        if(!control.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()))
            throw new IllegalStateException("Synthetic control required");
        Path receipt=control.resolve("receipt");
        try(Connection c=ArchiveDrainWorker.connect(url)){
            if(args[0].equals("inspect")){
                if(args.length!=2)throw new IllegalArgumentException();
                var fields=Files.readAllLines(receipt);
                if(fields.size()!=2)throw new IllegalStateException("Receipt incomplete");
                try(var p=c.prepareStatement("SELECT state FROM app.mrr_test_ld_token WHERE id=? AND artifact=?")){
                    p.setObject(1,UUID.fromString(fields.get(0)));p.setString(2,fields.get(1));
                    try(var r=p.executeQuery()){
                        if(!r.next())throw new IllegalStateException("Unknown lease");
                        String state=r.getString(1);
                        System.out.println("RECONCILE "+state);
                        if(state.equals("OPEN"))System.out.println("RECOVERY_BLOCKED");
                    }
                }
                return;
            }
        }
        if(!args[0].equals("spawn")||args.length!=8)throw new IllegalArgumentException();
        var worker=Arrays.copyOfRange(args,2,args.length);
        // Trusted synthetic receipt persists independently of the original supervisor JVM.
        Files.write(receipt,List.of(worker[0],worker[4]),StandardOpenOption.CREATE_NEW);
        var command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xmx96m","-cp",System.getProperty("java.class.path"),ArchiveDrainWorker.class.getName()));
        command.addAll(List.of(worker));command.add(control.toString());
        var child=new ProcessBuilder(command).redirectErrorStream(true)
            .redirectOutput(control.resolve("worker.log").toFile()).start();
        System.out.println("SUPERVISING "+child.pid());System.out.flush();
        if(!child.waitFor(55,java.util.concurrent.TimeUnit.SECONDS)){
            child.destroyForcibly();throw new IllegalStateException("Worker timeout");
        }
        if(child.exitValue()!=0)throw new IllegalStateException("Worker failure");
    }
}
