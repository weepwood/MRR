package com.weepwood.imgapi.repository;

import org.junit.jupiter.api.Test;

import static com.weepwood.imgapi.repository.ArchiveIdentityPeerObservation.classify;
import static com.weepwood.imgapi.repository.ArchiveIdentityPeerObservation.State.*;
import static org.assertj.core.api.Assertions.*;

class ArchiveIdentityPeerObservationTest {
    private static final String VERSION = "a".repeat(64);

    @Test
    void boundedPartialEvidenceIsNotFullClearance() {
        var observed = classify("PARTIAL_NO_CONFLICT",50,2,1,VERSION);
        assertThat(observed.state()).isEqualTo(PARTIAL_NO_CONFLICT);
        assertThat(observed.statisticsCountLowerBound()).isEqualTo(50);
        assertThat(observed.fingerprint()).isEqualTo(VERSION);
        var unchecked = classify("NOT_CHECKED",null,null,null,null);
        assertThat(unchecked.statisticsCountLowerBound()).isNull();
        assertThat(unchecked.state()).isEqualTo(NOT_CHECKED);
    }

    @Test
    void blockedAndCappedObservationsCannotCarryFingerprints() {
        assertThat(classify("CONFLICT",1,1,2,null).state()).isEqualTo(CONFLICT);
        assertThat(classify("INCOMPLETE_CLAIMS",1,1,1,null).state()).isEqualTo(INCOMPLETE_CLAIMS);
        for (var counts : new Integer[][]{{51,0,1},{1,51,0},{0,1,51}}) {
            assertThat(classify("LIMIT_REACHED",counts[0],counts[1],counts[2],null).state()).isEqualTo(LIMIT_REACHED);
            assertThatThrownBy(()->classify("PARTIAL_NO_CONFLICT",counts[0],counts[1],counts[2],VERSION))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(()->classify("CONFLICT",1,1,2,VERSION)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void malformedSummaryFailsClosedAndDigestIsInternal() throws Exception {
        assertThatThrownBy(()->classify("CLEAR",1,1,1,VERSION)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->classify("PARTIAL_NO_CONFLICT",1,null,1,VERSION)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->classify("PARTIAL_NO_CONFLICT",-1,1,1,VERSION)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->classify("PARTIAL_NO_CONFLICT",1,1,1,"bad")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->classify("LIMIT_REACHED",50,50,50,null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->classify("NOT_CHECKED",0,0,0,null)).isInstanceOf(IllegalStateException.class);
        var result = classify("PARTIAL_NO_CONFLICT",1,1,1,VERSION);
        assertThat(result.toString()).doesNotContain(VERSION);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result)).doesNotContain("fingerprint",VERSION);
    }
}
