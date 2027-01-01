package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.*;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.impl.DataQualityServiceImpl;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.utils.AuthContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;

final class ArchiveEnforceExtendedWorker extends PostgresqlIntegrationTestSupport {
    record RuntimeContext(JdbcTemplate db,PlatformTransactionManager manager,DataQualityRepairOrderService orders,ArchiveUnifiedEditCommand command){}
    @SuppressWarnings("unchecked")
    static <T> T proxy(T service,PlatformTransactionManager manager){
        var factory=new ProxyFactory(service);factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager,new AnnotationTransactionAttributeSource()));
        return (T)factory.getProxy();
    }
    static DriverManagerDataSource source(String role,String password){
        var ds=new DriverManagerDataSource(postgresqlJdbcUrl(),role,password);ds.setDriverClassName("org.postgresql.Driver");return ds;
    }
    static RuntimeContext runtime(DriverManagerDataSource ds,Runnable afterAdmission) throws Exception{
        return runtime(ds,afterAdmission,()->{});
    }
    static RuntimeContext runtime(javax.sql.DataSource ds,Runnable afterAdmission,Runnable beforeCommit) throws Exception{
        var db=new JdbcTemplate(ds);var manager=new DataSourceTransactionManager(ds);
        var config=new org.apache.ibatis.session.Configuration();
        config.addMapper(AuthUserMapper.class);config.addMapper(AuthRoleMapper.class);
        var factory=new SqlSessionFactoryBean();factory.setDataSource(ds);factory.setConfiguration(config);
        var session=new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var access=new MedicalAccess(session.getMapper(AuthUserMapper.class),session.getMapper(AuthRoleMapper.class));
        var orders=proxy(new DataQualityRepairOrderService(db,new DataQualityServiceImpl(db,new SimpleMeterRegistry()),
            mock(DeploymentReadinessService.class),mock(MaintenanceModeService.class),true,access,new ConcurrentMapCacheManager()),manager);
        var patients=proxy(new PatientImportService(db,new TabularImportFileReader(),access),manager);
        return new RuntimeContext(db,manager,orders,new ArchiveUnifiedEditCommand(db,access,orders,manager,true,patients,afterAdmission,beforeCommit));
    }
    static void as(long id){var a=new AuthSession();a.setId(id);AuthContext.setCurrentUser(a);}
    static Map<String,String> fields(String label){
        return switch(label){
            case "box" -> Map.of("remark","synthetic-new");
            case "scan-apply","box-apply" -> Map.of();
            case "patient-edit" -> Map.of("department","synthetic-new","bingqu","ward","chuangwei","bed");
            case "patient-create" -> Map.of("bah","10340004","sjh","7940004","name","synthetic");
            case "crash" -> Map.of("bah","10340005","sjh","7940005","name","synthetic");
            case "fresh" -> Map.of("bah","10340006","sjh","7940006","name","synthetic");
            default -> throw new IllegalArgumentException("unknown synthetic label");
        };
    }
    record Entry(String label,long actor,Command command){
        String encode(){return String.join("|",label,Long.toString(actor),command.operation().toString(),command.family().name(),
            Long.toString(command.source()),command.action().name(),Long.toString(command.version()),command.snapshot(),Objects.toString(command.order(),""));}
        static Entry decode(String s){
            String[] p=s.split("\\|",-1);
            return new Entry(p[0],Long.parseLong(p[1]),new Command(UUID.fromString(p[2]),Family.valueOf(p[3]),Long.parseLong(p[4]),
                Action.valueOf(p[5]),Long.parseLong(p[6]),p[7],p[8].isEmpty()?null:Long.valueOf(p[8]),fields(p[0])));
        }
    }
    static Result run(ArchiveEnforceGate gate,Entry e){as(e.actor);return gate.run(e.command);}
    public static void main(String[] args) throws Exception{
        var control=source(postgresqlUsername(),postgresqlPassword());var owner=new JdbcTemplate(control);
        assertThat(owner.queryForObject("SHOW data_directory",String.class)).isEqualTo(System.getenv("MRR_W5_DATA"));
        assertThat(owner.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(owner.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        var ds=source("mrr_w5_writer",System.getenv("MRR_W5_WRITER_PW"));
        var rt=runtime(ds,args[0].equals("crash")?()->Runtime.getRuntime().halt(42):()->{});
        assertThat(rt.db.queryForObject("SELECT session_user::text",String.class)).isEqualTo("mrr_w5_writer");
        var gate=new ArchiveEnforceGate(owner,new DataSourceTransactionManager(control),rt.command,true,()->{},ArchiveEnforceGate.Profile.EXTENDED);
        var entries=Arrays.stream(System.getenv("MRR_W5_ENTRIES").split("\n")).map(Entry::decode).toList();
        var normal=entries.subList(0,5);var crash=entries.get(5);var fresh=entries.get(6);
        switch(args[0]){
            case "commit" -> {
                assertThat(gate.state().mode()).isEqualTo("OFF");
                assertThat(run(gate,normal.getFirst())).isEqualTo(new Result("OFF","DISABLED"));
                assertThat(gate.enable(false)).isFalse();assertThat(gate.enable(true)).isTrue();
                for(Entry e:normal)assertThat(run(gate,e).state()).as(e.label).isEqualTo("COMMITTED");
            }
            case "replay" -> {
                assertThat(gate.state().mode()).isEqualTo("ENFORCE");
                for(Entry e:normal)assertThat(run(gate,e).state()).as(e.label).isEqualTo("COMMITTED");
            }
            case "crash" -> {run(gate,crash);throw new AssertionError("crash hook did not exit");}
            case "recover" -> {
                assertThat(gate.state().mode()).isEqualTo("ENFORCE");
                assertThat(run(gate,fresh)).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
                assertThat(gate.state().latched()).isTrue();
                assertThat(run(gate,crash)).isEqualTo(new Result("OFF","CIRCUIT_OPEN"));
                assertThat(gate.enable(true)).isFalse();assertThat(gate.reset(true)).isFalse();
                assertThat(gate.recoverGap(crash.command.operation(),false)).isFalse();
                assertThat(gate.recoverGap(crash.command.operation(),true)).isTrue();
                assertThat(gate.recoverGap(crash.command.operation(),true)).isFalse();
                assertThat(gate.reset(true)).isTrue();assertThat(run(gate,fresh).state()).isEqualTo("OFF");
                assertThat(gate.enable(true)).isTrue();
                assertThat(run(gate,crash)).isEqualTo(new Result("REJECTED","RECOVERED_NO_COMMIT"));
                assertThat(run(gate,fresh).state()).isEqualTo("COMMITTED");
                assertThat(gate.off().mode()).isEqualTo("OFF");
            }
            case "off" -> {
                assertThat(gate.state().mode()).isEqualTo("OFF");assertThat(gate.state().latched()).isFalse();
                for(Entry e:entries)assertThat(run(gate,e).state()).isEqualTo("OFF");
            }
            default -> throw new IllegalArgumentException("unknown phase");
        }
        AuthContext.clear();System.out.println("W5_EXTENDED_PROCESS phase="+args[0]+" pid="+ProcessHandle.current().pid()+" OK");
    }
}
