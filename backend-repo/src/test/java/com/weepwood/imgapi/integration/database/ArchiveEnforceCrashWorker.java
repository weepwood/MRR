package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static com.weepwood.imgapi.integration.database.ArchiveEnforceExtendedWorker.*;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;

/** Synthetic child only. Commit acknowledgement loss is injected at JDBC boundary. */
final class ArchiveEnforceCrashWorker extends PostgresqlIntegrationTestSupport {
    static final class CommitAckLoss extends DelegatingDataSource {
        final AtomicBoolean armed=new AtomicBoolean(), lost=new AtomicBoolean();
        CommitAckLoss(DataSource delegate){super(delegate);}
        @Override public Connection getConnection() throws SQLException{return wrap(super.getConnection());}
        @Override public Connection getConnection(String user,String password) throws SQLException{return wrap(super.getConnection(user,password));}
        Connection wrap(Connection real){
            return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
                try{
                    Object result=method.invoke(real,args);
                    if(method.getName().equals("commit")&&armed.compareAndSet(true,false)){
                        lost.set(true);
                        throw new SQLException("synthetic lost commit acknowledgement","08006");
                    }
                    return result;
                }catch(InvocationTargetException e){throw e.getCause();}
            });
        }
    }
    public static void main(String[] args) throws Exception{
        var control=source(postgresqlUsername(),postgresqlPassword());var owner=new JdbcTemplate(control);
        String data=owner.queryForObject("SHOW data_directory",String.class);
        assertThat(data).isEqualTo(System.getenv("MRR_W5_DATA"));
        assertThat(data).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(owner.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        var ds=source("mrr_w5_writer",System.getenv("MRR_W5_WRITER_PW"));
        var entry=Entry.decode(System.getenv("MRR_W5_ENTRY"));
        var ack=new CommitAckLoss(ds);var ref=new AtomicReference<RuntimeContext>();
        boolean loseAck=args[0].equals("ack");
        Runnable boundary=()->{
            var db=ref.get().db();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(db.queryForObject("SELECT state FROM app.mrr_test_w4_edit_command WHERE operation_id=?",String.class,entry.command().operation())).isEqualTo("COMMITTED");
            assertThat(db.queryForObject("SELECT count(*) FROM app.mrr_test_w4_edit_event WHERE operation_id=?",Long.class,entry.command().operation())).isEqualTo(2);
            if(loseAck){ack.armed.set(true);return;}
            try{
                Path marker=Path.of(System.getenv("MRR_W5_MARKER"));
                Files.writeString(marker,db.queryForObject("SELECT pg_backend_pid()",Integer.class).toString(),StandardOpenOption.CREATE_NEW);
                db.execute("SET LOCAL client_connection_check_interval=100");
                db.execute("SELECT pg_sleep(60)");
                throw new AssertionError("fault did not interrupt transaction");
            }catch(java.io.IOException e){throw new IllegalStateException(e);}
        };
        var rt=runtime(loseAck?ack:ds,()->{},boundary);ref.set(rt);
        assertThat(rt.db().queryForObject("SELECT session_user::text",String.class)).isEqualTo("mrr_w5_writer");
        var gate=new ArchiveEnforceGate(owner,new DataSourceTransactionManager(control),rt.command(),true,()->{},ArchiveEnforceGate.Profile.EXTENDED);
        Result result=run(gate,entry);
        if(loseAck){
            assertThat(ack.lost.get()).isTrue();
            assertThat(result).isEqualTo(new Result("UNAVAILABLE","OUTCOME_UNKNOWN"));
            assertThat(gate.state().latched()).isTrue();
            System.out.println("W5_COMMIT_ACK actual_commit_returned=1 caller_unknown=1");
        }else{
            throw new AssertionError("mid-transaction fault unexpectedly returned");
        }
    }
}
