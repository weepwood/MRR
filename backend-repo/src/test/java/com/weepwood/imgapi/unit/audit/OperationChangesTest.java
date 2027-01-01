package com.weepwood.imgapi.unit.audit;

import com.weepwood.imgapi.audit.OperationChanges;
import com.weepwood.imgapi.entity.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OperationChangesTest {
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @BeforeEach void open() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }
    @AfterEach void clear() {
        RequestContextHolder.resetRequestAttributes();
        TransactionSynchronizationManager.clear();
    }
    private String description(String action) {
        var log = new Log();
        log.setAuditAction(action);
        OperationChanges.annotate(request,log);
        return log.getAuditDescription();
    }
    private void commit() {
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
    }

    @Test void publishOnlyAfterCommitAndNeverExposeValuesOrAttachToAnotherAction() {
        var a=new Patient();
        a.setName("sensitive-before");
        a.setIdCard("secret-card");
        var b=new Patient();
        b.setName("sensitive-after");
        b.setDepartment("private-unit");
        OperationChanges.patient(a,b);
        assertThat(description("PATIENT_EDIT")).isNull();
        commit();
        assertThat(description("BOX_EDIT")).isNull();
        String text=description("PATIENT_EDIT");
        assertThat(text).doesNotContain("sensitive","private-unit","secret-card");
        var changes=OperationChanges.read("PATIENT_EDIT",text);
        assertThat(changes).extracting(c -> c.field()).containsExactly("姓名","证件号","科室");
        assertThat(changes.get(0).after()).contains("修改");
        assertThat(changes.get(1).after()).isEqualTo("未填写");
        assertThat(changes.get(2).before()).isEqualTo("未填写");
        assertThat(OperationChanges.read("PATIENT_EDIT","DIFF1|NAME:SET:untrusted")).isEmpty();
    }
    @Test void unchangedOrRolledBackWritesNeverBecomeEvidence() {
        OperationChanges.patient(new Patient(),new Patient());
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        var box = new ArchiveBoxRecord();
        box.setStatus("MISSING");
        OperationChanges.box(new ArchiveBoxRecord(),box);
        TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(description("BOX_EDIT")).isNull();
    }
    @Test void roleDeltaUsesOnlyKnownPermissionNamesAndSkipsUnchangedGrants() {
        OperationChanges.role(new AuthRole(),null,null,null,List.of("record:read","log:read"),
                List.of("record:read","record:edit","private-grant"));
        commit();
        var raw = description("UPDATE_ROLE");
        var rows=OperationChanges.read("UPDATE_ROLE",raw);
        assertThat(raw).doesNotContain("private-grant");
        assertThat(rows).extracting(c -> c.field()).containsExactly("log:read","record:edit","其他授权");
        assertThat(rows.get(0).after()).isEqualTo("无权限");
        assertThat(rows.get(1).after()).isEqualTo("有权限");
    }
    @Test void statusChangesAreReadableAndFreeTextIsNot() {
        var user = new AuthUser();
        user.setRoleCode("private-role");
        user.setStatus("active");
        OperationChanges.account("USER_UPDATED",user,"READER","disabled","private-display");
        commit();
        var raw=description("USER_UPDATED");
        assertThat(raw).doesNotContain("private-role","private-display");
        assertThat(OperationChanges.read("USER_UPDATED",raw)).extracting(c -> c.after())
                .containsExactly("停用","只读","已填写（脱敏）");
    }
}
