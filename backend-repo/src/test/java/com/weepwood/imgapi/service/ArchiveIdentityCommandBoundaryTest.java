package com.weepwood.imgapi.service;

import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveIdentityCommandCandidate.Command;
import com.weepwood.imgapi.service.ArchiveIdentityCommandCandidate.State;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ArchiveIdentityCommandBoundaryTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final UUID operation = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();

    @Test
    void disabledCandidateCannotStartOrRecoverEvenWithWellFormedInput() {
        var service = new ArchiveIdentityCommandCandidate(jdbc, access, transactions);
        var command = new Command(operation, material, Map.of("bah", "synthetic-code"));
        assertThat(service.create(command).state()).isEqualTo(State.OFF);
        assertThat(command.toString()).doesNotContain("synthetic-code", operation.toString(), material.toString());
        assertThat(service.detectGaps()).isZero();
        assertThat(service.recoverGap(operation)).isFalse();
        verifyNoInteractions(jdbc, transactions, access);
    }

    @Test
    void invalidIdentityAndUnownedFieldsNeverReachAdmission() {
        var service = new ArchiveIdentityCommandCandidate(jdbc, access, transactions, true,
                (actor, ref, bah, shelf) -> { throw new AssertionError("unexpected material authorization"); });
        var zero = new UUID(0, 0);
        assertThat(service.create(null).reason()).isEqualTo("INVALID_COMMAND");
        assertThat(service.create(new Command(zero, material, Map.of())).reason()).isEqualTo("INVALID_COMMAND");
        assertThat(service.create(new Command(operation, zero, Map.of())).reason()).isEqualTo("INVALID_COMMAND");
        assertThat(service.create(new Command(operation, material, null)).reason()).isEqualTo("INVALID_COMMAND");
        assertThat(service.recoverGap(zero)).isFalse();
        for (var field : new String[]{"id", "archive_id", "patientName", "revision"}) {
            var rejected = service.create(new Command(operation, material, Map.of(field, "synthetic-value")));
            assertThat(rejected.state()).isEqualTo(State.REJECTED);
            assertThat(rejected.reason()).isEqualTo("FIELD_OWNERSHIP");
            assertThat(rejected.toString()).doesNotContain("synthetic-value");
        }
        for (var field : new String[]{"bah", "sjh"}) {
            assertThat(service.create(new Command(operation, material, Map.of(field, "8".repeat(65)))).reason())
                    .isEqualTo("CODE_LIMIT");
        }
        assertThat(service.create(new Command(operation, material, Map.of(), -1L)).reason()).isEqualTo("INVALID_REVISION");
        verifyNoInteractions(jdbc, transactions, access);
    }
}
