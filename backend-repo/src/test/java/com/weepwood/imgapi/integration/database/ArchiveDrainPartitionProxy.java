package com.weepwood.imgapi.integration.database;

import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Loopback-only byte forwarding; cut the worker path without touching PG or host networking. */
final class ArchiveDrainPartitionProxy implements AutoCloseable {
    private final ServerSocket listener=new ServerSocket(0,16,InetAddress.getByName("127.0.0.1"));
    private final ExecutorService threads=Executors.newVirtualThreadPerTaskExecutor();
    private final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
    private boolean partitioned;
    private volatile Throwable failure;
    ArchiveDrainPartitionProxy(int upstream)throws IOException{
        threads.submit(()->{
            try{
                while(!listener.isClosed()){
                    Socket client=listener.accept();
                    synchronized(this){
                        if(partitioned||listener.isClosed()){closeSocket(client);continue;}
                        Socket server=new Socket("127.0.0.1",upstream);
                        sockets.add(client);sockets.add(server);
                        threads.submit(()->pipe(client,server));
                        threads.submit(()->pipe(server,client));
                    }
                }
            }catch(IOException e){if(!listener.isClosed())failure=e;}
        });
    }
    private void pipe(Socket from,Socket to){
        try{from.getInputStream().transferTo(to.getOutputStream());}
        catch(IOException ignored){}
        finally{closeSocket(from);closeSocket(to);sockets.remove(from);sockets.remove(to);}
    }
    int port(){return listener.getLocalPort();}
    synchronized void partition(){partitioned=true;sockets.forEach(ArchiveDrainPartitionProxy::closeSocket);}
    synchronized void heal(){partitioned=false;}
    private static void closeSocket(Socket s){try{s.close();}catch(IOException ignored){}}
    @Override public void close()throws Exception{
        synchronized(this){listener.close();partition();threads.shutdownNow();}
        if(!threads.awaitTermination(5,TimeUnit.SECONDS))throw new IllegalStateException("Proxy termination timeout");
        if(failure!=null)throw new IllegalStateException("Proxy failed",failure);
    }
}
