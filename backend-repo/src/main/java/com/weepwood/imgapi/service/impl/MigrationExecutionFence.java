package com.weepwood.imgapi.service.impl;

import org.springframework.stereotype.Component;
import javax.sql.DataSource;
import java.sql.*;
import java.util.UUID;

/**
 * One pinned PostgreSQL session plus a durable marker. Session loss never authorizes takeover.
 * All callers must drain their remote work before closing the lease.
 */
@Component
public final class MigrationExecutionFence {
    static final int LOCK_NAMESPACE=1297240646, LOCK_ID=1;
    private final DataSource dataSource;
    public MigrationExecutionFence(DataSource dataSource){this.dataSource=dataSource;}

    public static final class Unavailable extends IllegalStateException {
        Unavailable(){super("迁移执行围栏不可用，请确认其他执行器已停止；异常中断须离线恢复");}
    }

    public Lease acquire(String operation){
        Connection connection=null;
        boolean locked=false;
        try{
            connection=dataSource.getConnection();
            if(!connection.getAutoCommit())connection.setAutoCommit(true);
            try(var query=connection.prepareStatement("SELECT pg_try_advisory_lock(?,?)")){
                query.setQueryTimeout(5);query.setInt(1,LOCK_NAMESPACE);query.setInt(2,LOCK_ID);
                try(var result=query.executeQuery()){locked=result.next()&&result.getBoolean(1);}
            }
            if(!locked)throw new Unavailable();
            UUID token=UUID.randomUUID();
            try(var insert=connection.prepareStatement("""
                INSERT INTO app.migration_execution_fence(singleton,owner_token,operation,backend_pid)
                VALUES(true,?,?,pg_backend_pid()) ON CONFLICT(singleton) DO NOTHING
                """)){
                insert.setQueryTimeout(5);insert.setObject(1,token);insert.setString(2,operation);
                if(insert.executeUpdate()!=1)throw new Unavailable();
            }
            return new Lease(connection,token);
        }catch(SQLException|RuntimeException failure){
            // An unconfirmed advisory-lock response could still have acquired the lock.
            // Evict the physical session instead of returning an ambiguous lock to the pool.
            if(!(failure instanceof Unavailable))discard(connection);
            releaseSession(connection,locked);
            throw new Unavailable();
        }
    }

    private void discard(Connection connection){
        if(connection==null)return;
        try{
            if(dataSource.isWrapperFor(com.zaxxer.hikari.HikariDataSource.class))
                dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).evictConnection(connection);
            else connection.abort(Runnable::run);
        }catch(SQLException|RuntimeException ignored){
            try{connection.abort(Runnable::run);}catch(SQLException|RuntimeException ignoredAgain){}
        }
    }
    private void releaseSession(Connection connection,boolean locked){
        if(connection==null)return;
        try{
            if(locked){
                try(var q=connection.prepareStatement("SELECT pg_advisory_unlock(?,?)")){
                    q.setQueryTimeout(5);q.setInt(1,LOCK_NAMESPACE);q.setInt(2,LOCK_ID);
                    try(var result=q.executeQuery()){if(!result.next()||!result.getBoolean(1))throw new SQLException("unlock not confirmed");}
                }
            }
        }catch(SQLException|RuntimeException uncertain){discard(connection);}
        finally{try{connection.close();}catch(SQLException ignored){discard(connection);}}
    }

    public final class Lease implements AutoCloseable {
        private final Connection connection;
        private final UUID token;
        private boolean lost,closed,dispatched;
        private long lastHeartbeat=Long.MIN_VALUE;
        private Lease(Connection connection,UUID token){this.connection=connection;this.token=token;}
        public synchronized void check(){
            if(lost||closed)throw new Unavailable();
            long now=System.nanoTime();
            // Every boundary verifies the same physical session and marker; persist heartbeat
            // only every 5 seconds to avoid extra WAL writes per image.
            boolean heartbeat=lastHeartbeat==Long.MIN_VALUE||now-lastHeartbeat>=5_000_000_000L;
            String sql=heartbeat?
                "UPDATE app.migration_execution_fence SET heartbeat_at=statement_timestamp() WHERE singleton AND owner_token=? AND backend_pid=pg_backend_pid() RETURNING 1":
                "SELECT 1 FROM app.migration_execution_fence WHERE singleton AND owner_token=? AND backend_pid=pg_backend_pid()";
            try(var query=connection.prepareStatement(sql)){
                query.setQueryTimeout(5);query.setObject(1,token);
                try(var result=query.executeQuery()){if(!result.next())throw new SQLException("execution ownership lost");}
                if(heartbeat)lastHeartbeat=now;
            }catch(SQLException|RuntimeException unavailable){lost=true;throw new Unavailable();}
        }
        public synchronized void dispatched(){dispatched=true;}
        public synchronized void closeIfNotDispatched(){if(!dispatched)close();}
        @Override public synchronized void close(){
            if(closed)return;
            closed=true;
            try{
                if(!lost){
                    // Never clear evidence of unsettled image claims or a running coordinator.
                    try(var delete=connection.prepareStatement("""
                        DELETE FROM app.migration_execution_fence WHERE singleton AND owner_token=?
                        AND backend_pid=pg_backend_pid()
                        AND NOT EXISTS(SELECT 1 FROM app.mr_scan WHERE migration_status='migrating')
                        AND NOT EXISTS(SELECT 1 FROM app.migration_job WHERE status IN ('pending','running','cancelling'))
                        """)){
                        delete.setQueryTimeout(5);delete.setObject(1,token);delete.executeUpdate();
                    }
                }
            }catch(SQLException|RuntimeException ignored){lost=true;}
            finally{releaseSession(connection,true);}
        }
    }
}
