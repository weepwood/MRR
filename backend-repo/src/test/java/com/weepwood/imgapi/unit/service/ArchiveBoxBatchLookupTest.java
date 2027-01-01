package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.audit.UserOperation;
import com.weepwood.imgapi.dto.req.ArchiveBoxLookupRequest;
import com.weepwood.imgapi.dto.req.ArchiveBoxLookupRequest.Item;
import com.weepwood.imgapi.dto.resp.ArchiveBoxLookupRow;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.service.impl.ArchiveBoxRecordServiceImpl;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ArchiveBoxBatchLookupTest {
    private final ArchiveBoxRecordMapper mapper = mock(ArchiveBoxRecordMapper.class);
    private final ArchiveBoxRecordServiceImpl service = new ArchiveBoxRecordServiceImpl(mapper, null, null);

    private ArchiveBoxRecord sample(String sjh) {
        var row = new ArchiveBoxRecord();
        row.setSjh(sjh);
        row.setBah("00000789");
        row.setBoxNo("A-001");
        row.setStatus("NORMAL");
        return row;
    }

    @Test
    void singleQueryKeepsOriginalOrderAndNeverInfersAnIdentity() {
        var shelves = List.of("00001234", "1234", "DUP", "MISS");
        var missing = sample("MISS");
        missing.setStatus("MISSING");
        missing.setBoxNo(null);
        when(mapper.findByShelfCodes(shelves)).thenReturn(List.of(
                sample("DUP"), sample("00001234"), missing, sample("DUP")));
        var result = service.lookupBatch(new ArchiveBoxLookupRequest(List.of(
                new Item(null, "00001234"), new Item(null, "1234"), new Item("789", "00001234"),
                new Item("00000789", "00001234"), new Item(null, "DUP"), new Item(null, "MISS"))));
        assertThat(result).extracting(ArchiveBoxLookupRow::status)
                .containsExactly("NORMAL", "NOT_FOUND", "MISMATCH", "NORMAL", "AMBIGUOUS", "MISSING");
        assertThat(result.get(0).bah()).isEqualTo("00000789");
        assertThat(result.get(2).bah()).isEqualTo("789");
        assertThat(result.get(2).boxNo()).isNull();
        assertThat(result.get(4).boxNo()).isNull();
        verify(mapper).findByShelfCodes(shelves);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void rejectsUnicodeSeparatorsInEitherColumn() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new ArchiveBoxLookupRequest(List.of(new Item("A\u3000B", "0001"))))).isNotEmpty();
            assertThat(validator.validate(new ArchiveBoxLookupRequest(List.of(new Item(null, "00\u00a001"))))).isNotEmpty();
        }
    }

    @Test
    void inputLimitsAndAuditRoutes() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (var input : List.of(new ArchiveBoxLookupRequest(List.of()),
                    new ArchiveBoxLookupRequest(Collections.nCopies(201, new Item(null, "A"))),
                    new ArchiveBoxLookupRequest(List.of(new Item(null, "  "))),
                    new ArchiveBoxLookupRequest(List.of(new Item("x".repeat(65), "a"))),
                    new ArchiveBoxLookupRequest(List.of(new Item(null, "bad\tvalue"))))) {
                assertThat(validator.validate(input)).isNotEmpty();
            }
        }
        assertThat(UserOperation.ROUTES).anyMatch(r -> r.method().equals("POST")
                && r.template().endsWith("archive-box-records/batch-lookup") && r.action().equals("BOX_QUERY"));
        assertThat(UserOperation.ROUTES).anyMatch(r -> r.method().equals("POST")
                && r.template().endsWith("archive-box-records/batch-lookup/export") && r.action().equals("BOX_EXPORT"));
    }
}
