package com.weepwood.imgapi.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EncounterReadIdentityTest {
    private static JsonNode contract() throws Exception {
        try (var stream = EncounterReadIdentityTest.class.getResourceAsStream("/contracts/encounter-read-identity-v1.json")) {
            assertNotNull(stream);
            return new ObjectMapper().readTree(stream);
        }
    }

    @Test
    void sharedIdentityCases() throws Exception {
        var mapper = new ObjectMapper();
        for (var row : contract().get("identities")) {
            var identity = EncounterReadIdentity.read(row.get("bah").asText(null), row.get("sjh").asText(null));
            assertEquals(row.get("expected"), mapper.valueToTree(identity), row.get("label").asText());
        }
    }

    @Test
    void sharedArchiveIdCases() throws Exception {
        for (var row : contract().get("archiveIds")) {
            assertEquals(row.get("valid").asBoolean(), EncounterReadIdentity.validArchiveIdText(row.get("value").asText(null)), row.toString());
        }
        assertFalse(EncounterReadIdentity.validArchiveId(null));
        assertFalse(EncounterReadIdentity.validArchiveId(0L));
        assertFalse(EncounterReadIdentity.validArchiveId(-1L));
        assertTrue(EncounterReadIdentity.validArchiveId(Long.MAX_VALUE));
    }

    @Test
    void comparesBothEffectiveKeysRatherThanRawCodes() {
        var low = EncounterReadIdentity.read("00000123", null);
        assertTrue(EncounterReadIdentity.same(low, EncounterReadIdentity.read("123", "123")));
        assertFalse(EncounterReadIdentity.same(low, EncounterReadIdentity.read("123", "456")));
        assertFalse(EncounterReadIdentity.same(null, null));
        var high = EncounterReadIdentity.read("10000001", "20000001");
        assertTrue(EncounterReadIdentity.same(high, EncounterReadIdentity.read("010000001", "020000001")));
        assertFalse(EncounterReadIdentity.same(high, EncounterReadIdentity.read("10000001", "20000002")));
        assertFalse(EncounterReadIdentity.same(high, EncounterReadIdentity.read("10000002", "20000001")));
    }
}
