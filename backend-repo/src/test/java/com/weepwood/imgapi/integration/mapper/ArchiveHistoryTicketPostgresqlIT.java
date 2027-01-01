package com.weepwood.imgapi.integration.mapper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.config.IntegrationProperties;
import com.weepwood.imgapi.dto.req.ExternalArchiveTicketRequest;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ArchiveHistoryMapper;
import com.weepwood.imgapi.mapper.ExternalArchiveAccessMapper;
import com.weepwood.imgapi.service.ArchiveHistoryService;
import com.weepwood.imgapi.service.ExternalArchiveAccessService;
import com.weepwood.imgapi.service.ScanService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@org.springframework.test.context.TestPropertySource(properties = "mybatis.configuration.map-underscore-to-camel-case=true")
class ArchiveHistoryTicketPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired ArchiveHistoryMapper history;
    @Autowired ExternalArchiveAccessMapper tickets;
    @Autowired JdbcTemplate jdbc;

    @Autowired com.weepwood.imgapi.mapper.ScanMapper scans;

    @ParameterizedTest
    @ValueSource(strings = {"replace", "add", "disable", "client"})
    void explicitGrantNeverFollowsChangedImagesOrDisabledClient(String change) throws Exception {
        var config = com.weepwood.imgapi.integration.ExternalScopeFixture.enabled("synthetic-explicit");
        var client = config.getClients().getFirst();
        client.setSecret(UUID.randomUUID().toString());
        client.setAllowedIps(List.of("127.0.0.1"));
        var scanService = new com.weepwood.imgapi.service.impl.ScanServiceImpl(scans,
                mock(com.weepwood.imgapi.service.ImageTypeService.class), mock(com.weepwood.imgapi.security.MedicalAccess.class),
                mock(org.springframework.cache.CacheManager.class));
        var json = new ObjectMapper();
        var service = new ExternalArchiveAccessService(config, scanService, tickets, json, new ArchiveHistoryService(history));
        String insert = "insert into app.mr_scan(bah,sjh,uploadflag,filename) values('16138201','720911',1,?) returning id";
        int first = jdbc.queryForObject(insert,Integer.class,"synthetic-a.jpg");
        String path = "/api/v1/integration/archive/tickets";
        String body = "{\"externalUserId\":\"synthetic-staff\",\"bah\":\"16138201\",\"sjh\":\"720911\"}";
        var previous = RequestContextHolder.getRequestAttributes();
        var http = new MockHttpServletRequest("POST",path);
        http.setAttribute("requestId","synthetic-" + UUID.randomUUID());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
        try {
            var issued = new java.util.ArrayList<String>();
            for (int i=0; i<2; i++) {
                String timestamp = Long.toString(Instant.now().getEpochSecond());
                String nonce = UUID.randomUUID().toString();
                var digest = MessageDigest.getInstance("SHA-256").digest(body.getBytes(UTF_8));
                var signed = String.join("\n","POST",path,timestamp,nonce,HexFormat.of().formatHex(digest));
                var mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(client.getSecret().getBytes(UTF_8),"HmacSHA256"));
                String signature = HexFormat.of().formatHex(mac.doFinal(signed.getBytes(UTF_8)));
                issued.add(service.createTicket(client.getClientId(),timestamp,nonce,signature,"POST",path,body,
                        "127.0.0.1",json.readValue(body,ExternalArchiveTicketRequest.class)).token());
            }
            var active = service.consumeTicket(issued.getFirst(),"127.0.0.1");
            var grant = service.requireSession(active.token());
            assertThat(service.loadImages(grant,"16138201","720911")).singleElement()
                    .satisfies(row -> assertThat(row.getId()).isEqualTo(first));
            switch (change) {
                case "replace" -> {
                    jdbc.update("delete from app.mr_scan where id=?", first);
                    assertThat(jdbc.queryForObject(insert,Integer.class,"synthetic-b.jpg")).isNotEqualTo(first);
                }
                case "add" -> jdbc.queryForObject(insert,Integer.class,"synthetic-b.jpg");
                case "disable" -> jdbc.update("update app.mr_scan set uploadflag=0 where id=?", first);
                case "client" -> client.setEnabled(false);
                default -> throw new AssertionError(change);
            }
            assertThatThrownBy(() -> service.requireSession(active.token()))
                    .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
            assertThatThrownBy(() -> service.consumeTicket(issued.getLast(),"127.0.0.1"))
                    .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
            assertThat(jdbc.queryForObject("select count(*) from app.mr_external_archive_session where client_id=?",
                    Integer.class,client.getClientId())).isOne();
        } finally {
            if (previous == null) RequestContextHolder.resetRequestAttributes();
            else RequestContextHolder.setRequestAttributes(previous);
        }
    }

    private void stay(String bah, String sjh, String document) {
        Long id = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES (?,?) RETURNING id",
                Long.class, bah, sjh);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,idcard,name) VALUES (?,?,?,?,?)",
                id, bah, sjh, document, "synthetic-history");
    }

    @Test
    void disputedAnchorDoesNotDiscloseWhetherOtherAdmissionsExceedTheLimit() {
        String card = "00000120000102001X";
        stay("10271111", "722911", card);
        stay("10271112", "723912", card);
        stay("10271113", "724913", card);
        var service = new ArchiveHistoryService(history);
        assertThat(service.history("722911", 3)).hasSize(3);
        assertThatThrownBy(() -> service.history("722911", 2))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getReasonCode()).isEqualTo("ARCHIVE_HISTORY_LIMIT");
                });
        jdbc.update("INSERT INTO app.mr_patient(bah,sjh) VALUES ('00722911',NULL)");
        assertThat(service.history("722911", 1)).isEmpty();
        assertThat(service.history("723912", 2)).extracting(ArchiveHistoryMapper.Stay::sjh)
                .containsExactly("723912", "724913");
    }

    @Test
    void missingAndSharedPlaceholderDocumentsDoNotJoinAdmissions() {
        stay("10271111", "722911", null);
        stay("10271112", "723912", "000000000000000000");
        stay("10271113", "724913", "000000000000000000");
        for (String shelf : List.of("722911", "723912", "724913")) {
            assertThat(new ArchiveHistoryService(history).history(shelf, 1)).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"correction", "revocation", "logout", "expiry", "before-redemption", "expired-ticket"})
    void singleSignedShelfFindsOnlySameDocumentAndRejectsStaleAccess(String change) throws Exception {
        String card = "00000120000102001X";
        stay("10109001", "78109001", card);
        stay("10109002", "78109002", card);
        stay("10109001", "78109003", "000001200001020010");
        var config = new IntegrationProperties();
        var client = new IntegrationProperties.Client();
        client.setClientId("synthetic-history");
        client.setSecret(UUID.randomUUID().toString());
        client.setHistoryEnabled(true);
        client.setAllowedIps(List.of("127.0.0.1"));
        config.setClients(List.of(client));
        config.setEnabled(true);
        var json = new ObjectMapper();
        var service = new ExternalArchiveAccessService(config, mock(ScanService.class), tickets, json,
                new ArchiveHistoryService(history));
        String path = "/api/v1/integration/archive/tickets";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        String body = """
                {"externalUserId":"synthetic-staff","sjh":"78109001","scope":"HISTORY","allowDownload":false}
                """;
        var digest = MessageDigest.getInstance("SHA-256").digest(body.getBytes(UTF_8));
        var signed = String.join("\n","POST",path,timestamp,nonce,HexFormat.of().formatHex(digest));
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(client.getSecret().getBytes(UTF_8),"HmacSHA256"));
        var signature = HexFormat.of().formatHex(mac.doFinal(signed.getBytes(UTF_8)));
        var previous = RequestContextHolder.getRequestAttributes();
        var http = new MockHttpServletRequest("POST",path);
        http.setAttribute("requestId","synthetic-history-" + nonce);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
        try {
            var ticket = service.createTicket(client.getClientId(),timestamp,nonce,signature,"POST",path,body,
                    "127.0.0.1",json.readValue(body, ExternalArchiveTicketRequest.class));
            if ("before-redemption".equals(change) || "expired-ticket".equals(change)) {
                if ("before-redemption".equals(change)) {
                    jdbc.update("UPDATE app.mr_patient SET idcard=NULL WHERE sjh='78109002'");
                } else {
                    jdbc.update("UPDATE app.mr_external_archive_ticket SET expires_at=now() WHERE client_id=?", client.getClientId());
                }
                assertThatThrownBy(() -> service.consumeTicket(ticket.token(),"127.0.0.1"))
                        .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_external_archive_session WHERE client_id=?",
                        Integer.class, client.getClientId())).isZero();
                return;
            }
            var session = service.consumeTicket(ticket.token(),"127.0.0.1");
            assertThatThrownBy(() -> service.consumeTicket(ticket.token(),"127.0.0.1"))
                    .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
            var grant = service.requireSession(session.token());
            assertThat(grant.cases()).extracting(item -> item.getSjh()).containsExactly("78109001","78109002");
            assertThat(grant.allows("10109001","78109003")).isFalse();
            assertThat(jdbc.queryForObject("SELECT grant_json::text FROM app.mr_external_archive_session WHERE client_id=?",
                    String.class,client.getClientId())).doesNotContain(card,"synthetic-history");
            switch (change) {
                case "correction" -> jdbc.update("UPDATE app.mr_patient SET idcard=NULL WHERE sjh='78109002'");
                case "revocation" -> client.setHistoryEnabled(false);
                case "logout" -> service.revokeSession(session.token());
                case "expiry" -> jdbc.update("UPDATE app.mr_external_archive_session SET expires_at=now() WHERE client_id=?",
                        client.getClientId());
                default -> throw new AssertionError(change);
            }
            assertThatThrownBy(() -> service.requireSession(session.token())).isInstanceOfSatisfying(
                    BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }

    @Test
    void anotherAdmissionClaimingTheShelfViaLowBahBlocksOnlyThatStay() {
        String card = "00000120000102001X";
        stay("10271111", "722911", card);
        stay("10271111", "723912", card);
        var service = new ArchiveHistoryService(history);
        org.assertj.core.api.Assertions.assertThat(service.history("722911", 10)).hasSize(2);
        jdbc.update("insert into app.mr_patient(bah,sjh,idcard) values ('00722911',null,'synthetic-other')");
        org.assertj.core.api.Assertions.assertThat(service.history("722911", 10)).isEmpty();
        org.assertj.core.api.Assertions.assertThat(service.history("723912", 10))
                .extracting(ArchiveHistoryMapper.Stay::sjh).containsExactly("723912");
    }
}
