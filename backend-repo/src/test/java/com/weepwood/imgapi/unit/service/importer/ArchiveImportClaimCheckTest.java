package com.weepwood.imgapi.unit.service.importer;

import com.weepwood.imgapi.service.importer.ArchiveImportClaimCheck;
import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ArchiveImportClaimCheckTest {
    private static ArchiveImportClaimCheck.Claim claim(int row, String bah, String sjh) {
        return new ArchiveImportClaimCheck.Claim(row, bah, sjh);
    }

    private static DataExchangeImportSupport.ErrorCollector inspect(ArchiveImportClaimCheck.Claim... rows) {
        var errors = new DataExchangeImportSupport.ErrorCollector();
        ArchiveImportClaimCheck.validate(List.of(rows), errors);
        return errors;
    }

    @Test
    void highBahCanHaveDifferentShelvesAndMultipleScansPerShelf() {
        assertThat(inspect(claim(2,"10000001","20000001"), claim(3,"010000001","20000001"),
                claim(4,"10000001","20000002")).hasErrors()).isFalse();
    }

    @Test
    void distinctBahClaimsForOneShelfIncludeEveryAffectedRow() {
        var errors = inspect(claim(2,"10000001","20000001"), claim(3,"10000002","20000001"),
                claim(4,"10000001","20000001"), claim(5,"10000003","20000003"));
        assertThat(errors.errorRowCount()).isEqualTo(3);
        assertThat(errors.errors()).extracting("rowNumber").containsExactly(2,3,4);
    }

    @Test
    void normalizedShelfAliasesCannotPassThroughTheRawUpsertPath() {
        assertThat(inspect(claim(2,"10000001","20000001"),
                claim(3,"10000001","020000001")).errorRowCount()).isEqualTo(2);
    }

    @Test
    void implicitLowShelfAndHighExplicitClaimCompete() {
        assertThat(inspect(claim(2,"123",null),claim(3,"10000001","00000123")).errorRowCount()).isEqualTo(2);
    }

    @Test
    void lowBahWithDifferentShelvesConflictsEvenWhenRawBahIsPadded() {
        assertThat(inspect(claim(2,"123","321"),claim(3,"00000123","456")).errorRowCount()).isEqualTo(2);
    }

    @Test
    void rawLowAliasesAndMixedSelectorsNeedReview() {
        assertThat(inspect(claim(2,"123",null),claim(3,"00000123",null)).errorRowCount()).isEqualTo(2);
        assertThat(inspect(claim(2,"123",null),claim(3,"123","123")).errorRowCount()).isEqualTo(2);
    }

    @Test
    void thisPreflightDoesNotClaimAuthorityOrRejectEveryLegacyFormat() {
        assertThat(inspect(claim(2,null,"20000001"),claim(3,"10000001","20000001"),
                claim(4,"123","legacy-shelf"),claim(5,"234","other-shelf")).hasErrors()).isFalse();
    }

    @Test
    void errorCountingRemainsCompleteWhenDisplayIsTruncated() {
        var rows = new java.util.ArrayList<ArchiveImportClaimCheck.Claim>();
        for (int i=2;i<205;i++) rows.add(claim(i,"10000001","20000001"));
        rows.add(claim(205,"10000002","20000001"));
        var errors = new DataExchangeImportSupport.ErrorCollector();
        ArchiveImportClaimCheck.validate(rows,errors);
        assertThat(errors.errorRowCount()).isEqualTo(204);
        assertThat(errors.errors()).hasSize(200);
        assertThat(errors.truncated()).isTrue();
    }
}
