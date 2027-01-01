package com.weepwood.imgapi.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.config.IntegrationProperties;
import com.weepwood.imgapi.dto.req.ExternalArchiveTicketRequest;
import com.weepwood.imgapi.entity.ExternalArchiveStoredGrant;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ExternalArchiveAccessMapper;
import com.weepwood.imgapi.mapper.ArchiveHistoryMapper.Stay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExternalArchiveAccessServiceTest {

    private static final String CLIENT_ID = "his-system";
    private static final String SECRET = "test-secret-that-is-long-enough";
    private static final String PATH = "/api/v1/integration/archive/tickets";

    @Mock
    private ScanService scanService;

    @Mock
    private ExternalArchiveAccessMapper accessMapper;

    @Mock private ArchiveHistoryService history;
    private ObjectMapper objectMapper;
    private ExternalArchiveAccessService service;
    private IntegrationProperties properties;

    @BeforeEach
    void setUp() {
        properties = new IntegrationProperties();
        properties.setEnabled(true);
        properties.setTicketTtlSeconds(90);
        properties.setSessionTtlSeconds(1800);
        properties.setTimestampToleranceSeconds(300);
        properties.setMaxArchivesPerTicket(100);

        IntegrationProperties.Client client = new IntegrationProperties.Client();
        client.setClientId(CLIENT_ID);
        client.setSecret(SECRET);
        client.setEnabled(true);
        client.setAllowedIps(List.of("127.0.0.1"));
        properties.setClients(List.of(client));

        objectMapper = new ObjectMapper();
        when(scanService.archiveExportRevision(anyString(), anyString(), org.mockito.Mockito.eq(List.of()),
                org.mockito.Mockito.anyInt())).thenReturn("a".repeat(64));
        service = new ExternalArchiveAccessService(
                properties, scanService, accessMapper, objectMapper, history
        );
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("requestId","synthetic-external-audit");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
        when(accessMapper.insertAccessLog(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any())).thenReturn(1);
        when(accessMapper.insertNonce(anyString(), anyString(), any(LocalDateTime.class))).thenReturn(1);
        when(accessMapper.insertTicket(
                anyString(), anyString(), anyString(), anyBoolean(), anyString(),
                any(LocalDateTime.class), anyString()
        )).thenReturn(1);
        when(accessMapper.insertSession(
                anyString(), anyString(), anyString(), anyBoolean(), anyString(),
                any(LocalDateTime.class), anyString()
        )).thenReturn(1);
    }

    @org.junit.jupiter.api.AfterEach
    void clearRequestTrace() {
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    private ExternalArchiveAccessService.IssuedTicket issueHistory(ExternalArchiveTicketRequest request) throws Exception {
        String body = objectMapper.writeValueAsString(request);
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        return service.createTicket(CLIENT_ID, timestamp, nonce, signature(timestamp, nonce, body),
                "POST", PATH, body, "127.0.0.1", request);
    }

    private ExternalArchiveTicketRequest historyRequest() {
        properties.getClients().getFirst().setHistoryEnabled(true);
        var request = new ExternalArchiveTicketRequest();
        request.setScope("HISTORY");
        request.setExternalUserId("HIS-USER-10086");
        request.setSjh("71000001");
        return request;
    }

    @Test void historyKeepsAnchorFirstAndRechecksScopeBeforeServingImages() throws Exception {
        var request = historyRequest();
        var current = new Stay(41, 1, "4/5", "11000001", "71000001", "test-name", "A", "2024-05-01");
        var previous = new Stay(42, 2, "5/6", "11000002", "71000002", "test-name", "B", "2023-05-01");
        when(history.history(request.getSjh(),100)).thenReturn(List.of(current, previous));
        var ticket = issueHistory(request);
        assertThat(ticket.grant().cases()).extracting(item -> item.getSjh()).containsExactly("71000001","71000002");
        var saved = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(accessMapper).insertTicket(anyString(),anyString(),anyString(),anyBoolean(), saved.capture(),
                any(LocalDateTime.class),anyString());
        assertThat(saved.getValue()).contains("bindings").doesNotContain("test-name", "idCard", "2024-05-01");
        var stored = storedGrant(List.of());
        stored.setGrantJson(saved.getValue());
        when(accessMapper.consumeTicket(anyString())).thenReturn(stored);
        var session = service.consumeTicket(ticket.token(), "127.0.0.1");
        verify(accessMapper).insertSession(anyString(),anyString(),anyString(),anyBoolean(), saved.capture(),
                any(LocalDateTime.class),anyString());
        stored.setGrantJson(saved.getValue());
        when(accessMapper.findSession(anyString())).thenReturn(stored);
        when(accessMapper.touchSession(anyString())).thenReturn(1);
        var grant = service.requireSession(session.token());
        assertThat(grant.allowDownload()).isFalse();
        var scan = scan(7,previous.bah(),previous.sjh());
        scan.setArchiveId(42L);
        when(scanService.getFreshImageListByCode(anyString(),anyString(),anyString(),anyString())).thenReturn(List.of(scan));
        assertThat(service.loadImages(grant,previous.bah(),previous.sjh())).hasSize(1);
        scan.setArchiveId(41L);
        assertThat(grant.allows(scan)).isFalse();
        assertThatThrownBy(() -> service.loadImages(grant,previous.bah(),previous.sjh())).isInstanceOf(BusinessException.class);
        when(history.history(request.getSjh(),100)).thenReturn(List.of(current));
        assertThatThrownBy(() -> service.requireSession(session.token())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.consumeTicket(ticket.token(), "127.0.0.1")).isInstanceOf(BusinessException.class);
        properties.getClients().getFirst().setHistoryEnabled(false);
        when(history.history(request.getSjh(),100)).thenReturn(List.of(current,previous));
        assertThatThrownBy(() -> service.requireSession(session.token())).isInstanceOf(BusinessException.class);
    }

    @Test void historyRejectsDownloadAndMixedSelectors() {
        var req = historyRequest();
        req.setAllowDownload(true);
        assertThatThrownBy(() -> issueHistory(req)).isInstanceOf(BusinessException.class);
        req.setAllowDownload(false);
        req.setBahs(List.of("1234"));
        assertThatThrownBy(() -> issueHistory(req)).isInstanceOf(BusinessException.class);
        req.setBahs(List.of());
        req.setIdCard("invalid");
        assertThatThrownBy(() -> issueHistory(req)).isInstanceOf(BusinessException.class);
        req.setIdCard(null);
        req.setScope("UNKNOWN");
        assertThatThrownBy(() -> issueHistory(req)).isInstanceOf(BusinessException.class);
        org.mockito.Mockito.verifyNoInteractions(history);
    }

    @Test
    void signedHistoryRequiresOptInEvenForAValidShelf() throws Exception {
        String body = """
                {"externalUserId":"synthetic","scope":"HISTORY","sjh":"71000001"}
                """;
        var request = objectMapper.readerFor(ExternalArchiveTicketRequest.class)
                .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .<ExternalArchiveTicketRequest>readValue(body);
        when(scanService.getFreshImageListByCode(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(List.of(scan(1, "11000001", "71000001")));
        var timestamp = Long.toString(Instant.now().getEpochSecond());
        var nonce = UUID.randomUUID().toString();
        assertThatThrownBy(() -> service.createTicket(CLIENT_ID, timestamp, nonce, signature(timestamp, nonce, body),
                "POST", PATH, body, "127.0.0.1", request))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(403));
    }

    @Test
    void logoutRejectsAnUnexpectedUpdateCount() {
        when(accessMapper.revokeSession(anyString())).thenReturn(2);
        assertThatThrownBy(() -> service.revokeSession("synthetic"))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(503));
        verify(accessMapper, org.mockito.Mockito.never()).findSession(anyString());
    }

    @Test
    void logoutDoesNotClaimSuccessWhenConfirmationIsUnavailable() throws Exception {
        var stored = storedGrant(List.of(new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO("123", "", null, null, null)));
        when(accessMapper.findSession(anyString())).thenReturn(stored).thenThrow(new IllegalStateException("synthetic-db"));
        when(accessMapper.touchSession(anyString())).thenReturn(1);
        when(accessMapper.revokeSession(anyString())).thenReturn(0);
        var controller = new com.weepwood.imgapi.controller.ExternalArchiveController(objectMapper, service,
                org.mockito.Mockito.mock(ArchiveExportService.class), org.mockito.Mockito.mock(ImageContentService.class));
        var request = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/v1/external/archive/logout");
        request.setCookies(new jakarta.servlet.http.Cookie(ExternalArchiveAccessService.SESSION_COOKIE_NAME, "synthetic"));
        request.setAttribute("requestId", "synthetic-external-audit");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        assertThatThrownBy(() -> controller.logout(request, response))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(503);
                    assertThat(error.getMessage()).doesNotContain("synthetic-db");
                });
        assertThat(response.getHeader("Set-Cookie")).isNull();
        verify(accessMapper).insertAccessLog(CLIENT_ID, stored.getExternalUserId(), null, null,
                "SESSION_LOGOUT", null, request.getRemoteAddr(), null, "FAILED",
                "synthetic-external-audit", "REVOCATION_UNCONFIRMED");
    }

    @Test
    void externalAuditRetainsTrustedContextWithoutRawBrowserHeader() {
        var grant = new com.weepwood.imgapi.security.ExternalArchiveGrant(
                CLIENT_ID, "synthetic", false, System.currentTimeMillis() + 60000, List.of());
        service.recordAudit(grant, null, null, "SESSION_LOGOUT", null, "192.0.2.12",
                "synthetic-browser-marker", "synthetic-trace", "SUCCESS", null);
        verify(accessMapper).insertAccessLog(CLIENT_ID, "synthetic", null, null, "SESSION_LOGOUT",
                null, "192.0.2.12", null, "SUCCESS", "synthetic-trace", null);
    }

    @Test
    void externalListUsesExactRequestedCaseAndDoesNotSerializeInternalPathFields() {
        var a=new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO("123456","A",null,null,null);
        var b=new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO("654321","B",null,null,null);
        var grant=new com.weepwood.imgapi.security.ExternalArchiveGrant(CLIENT_ID,"synthetic",false,
                System.currentTimeMillis()+60000,List.of(a,b));
        var allowed=scan(1,"123456","A");
        allowed.setFilename("synthetic.jpg");allowed.setFolder("private-folder");
        allowed.setBrxh("private-person");allowed.setOpenerNo("private-operator");
        when(scanService.getFreshImageListByCode(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(List.of(allowed,scan(2,"654321","B")));
        assertThat(service.loadImages(grant,"123456","A")).singleElement().satisfies(dto->{
            assertThat(dto.getId()).isEqualTo(1);
            assertThat(dto.getImg_url()).endsWith("/1");
            assertThat(dto.getFolder()).isNull();
            assertThat(dto.getBrxh()).isNull();
            assertThat(dto.getOpenerNo()).isNull();
            assertThat(dto.getOssUrl()).isNull();
        });
    }

    @Test
    void resolvesMixedSelectorsAsUnionAndConsumesTicketOnlyOnce() throws Exception {
        when(scanService.getFreshImageListByCode(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String bah = invocation.getArgument(0);
                    String sjh = invocation.getArgument(2);
                    if ("2".equals(bah)) {
                        return List.of(scan(2, "2", "20"));
                    }
                    if ("3".equals(sjh)) {
                        return List.of(scan(3, "3", "3"));
                    }
                    if ("10000001".equals(bah) && "20000001".equals(sjh)) {
                        return List.of(scan(4, bah, sjh));
                    }
                    return List.of();
                });

        ExternalArchiveTicketRequest request = new ExternalArchiveTicketRequest();
        request.setExternalUserId("HIS-USER-10086");
        request.setBahs(List.of("2"));
        request.setSjhs(List.of("3"));
        ExternalArchiveTicketRequest.ArchiveSelector exact = new ExternalArchiveTicketRequest.ArchiveSelector();
        exact.setBah("10000001");
        exact.setSjh("20000001");
        request.setArchives(List.of(exact));

        String rawBody = "{\"externalUserId\":\"HIS-USER-10086\"}";
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        String signature = signature(timestamp, nonce, rawBody);

        ExternalArchiveAccessService.IssuedTicket ticket = service.createTicket(
                CLIENT_ID, timestamp, nonce, signature, "POST", PATH, rawBody,
                "127.0.0.1", request
        );

        assertThat(ticket.grant().cases()).hasSize(3);
        assertThat(ticket.grant().allows("1", "10")).isFalse();
        assertThat(ticket.grant().allows("2", "20")).isTrue();
        assertThat(ticket.grant().allows("3", "3")).isTrue();
        assertThat(ticket.grant().allows("10000001", "20000001")).isTrue();

        var storedJson=org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(accessMapper).insertTicket(anyString(),anyString(),anyString(),anyBoolean(),
                storedJson.capture(),any(LocalDateTime.class),anyString());
        assertThat(objectMapper.readTree(storedJson.getValue()).path("version").asInt()).isEqualTo(4);
        ExternalArchiveStoredGrant storedTicket = storedGrant(ticket.grant().cases());
        storedTicket.setGrantJson(storedJson.getValue());
        when(accessMapper.consumeTicket(anyString())).thenReturn(storedTicket, null);

        ExternalArchiveAccessService.IssuedSession session = service.consumeTicket(ticket.token(), "127.0.0.1");
        var sessionJson=org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(accessMapper).insertSession(anyString(),anyString(),anyString(),anyBoolean(),
                sessionJson.capture(),any(LocalDateTime.class),anyString());
        ExternalArchiveStoredGrant storedSession = storedGrant(session.grant().cases());
        storedSession.setGrantJson(sessionJson.getValue());
        storedSession.setExpiresAt(LocalDateTime.now().plusMinutes(30));
        when(accessMapper.findSession(anyString())).thenReturn(storedSession);
        when(accessMapper.touchSession(anyString())).thenReturn(1);

        assertThat(service.requireSession(session.token()).externalUserId()).isEqualTo("HIS-USER-10086");
        assertThatThrownBy(() -> service.consumeTicket(ticket.token(), "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无效");
    }

    @Test
    void rejectsIdCardSelectorsIncludingMixedExplicitSelectorsBeforeLookingUpAnyCase() throws Exception {
        for (String idCard : List.of("330000000000000000","330000000000001")) {
            var request = new ExternalArchiveTicketRequest();
            request.setExternalUserId("synthetic");
            request.setIdCard(idCard);
            request.setBah("123");
            String timestamp=String.valueOf(Instant.now().getEpochSecond());
            String nonce=UUID.randomUUID().toString();
            assertThatThrownBy(()->service.createTicket(CLIENT_ID,timestamp,nonce,signature(timestamp,nonce,"{}"),
                    "POST",PATH,"{}","127.0.0.1",request))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("身份证");
        }
        org.mockito.Mockito.verifyNoInteractions(scanService);
        org.mockito.Mockito.verify(accessMapper,org.mockito.Mockito.never()).insertTicket(
                anyString(),anyString(),anyString(),anyBoolean(),anyString(),any(LocalDateTime.class),anyString());
    }

    @Test
    void legacyOrUnknownScopeVersionCannotRestoreExternalCredentials() throws Exception {
        var item=new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO("10000001","20000001",null,null,null);
        for (String json : List.of(objectMapper.writeValueAsString(List.of(item)),
                "{\"version\":999,\"cases\":[]}", "{\"version\":2,\"cases\":[]}")) {
            var stored=storedGrant(List.of(item));
            stored.setGrantJson(json);
            when(accessMapper.consumeTicket(anyString())).thenReturn(stored);
            when(accessMapper.findSession(anyString())).thenReturn(stored);
            when(accessMapper.touchSession(anyString())).thenReturn(1);
            assertThatThrownBy(()->service.consumeTicket("synthetic","127.0.0.1"))
                    .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
            assertThatThrownBy(()->service.requireSession("synthetic"))
                    .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
        }
        org.mockito.Mockito.verify(accessMapper,org.mockito.Mockito.never()).insertSession(
                anyString(),anyString(),anyString(),anyBoolean(),anyString(),any(LocalDateTime.class),anyString());
        org.mockito.Mockito.verify(accessMapper,org.mockito.Mockito.never()).touchSession(anyString());
        org.mockito.Mockito.verifyNoInteractions(scanService);
    }

    @Test
    void rejectsSessionRevokedBetweenReadAndTouch() throws Exception {
        var stored = storedGrant(List.of(new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO("123","",null,null,null)));
        stored.setExpiresAt(LocalDateTime.now().plusMinutes(30));
        when(accessMapper.findSession(anyString())).thenReturn(stored);
        when(accessMapper.touchSession(anyString())).thenReturn(0);
        assertThatThrownBy(() -> service.requireSession("synthetic-session"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("过期或已退出");
    }

    @Test
    void requiresExactPairForNonUniqueLargeBah() throws Exception {
        ExternalArchiveTicketRequest request = new ExternalArchiveTicketRequest();
        request.setExternalUserId("HIS-USER-1");
        request.setBah("10000001");

        String rawBody = "{}";
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();

        assertThatThrownBy(() -> service.createTicket(
                CLIENT_ID,
                timestamp,
                nonce,
                signature(timestamp, nonce, rawBody),
                "POST",
                PATH,
                rawBody,
                "127.0.0.1",
                request
        ))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("必须在 archives 中同时提供上架号");
    }

    @Test
    void explicitSelectorCannotExpandIntoDifferentEncounter() throws Exception {
        var request=new ExternalArchiveTicketRequest();
        request.setExternalUserId("synthetic");
        request.setBah("10000001");
        request.setSjh("20000001");
        when(scanService.getFreshImageListByCode(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(List.of(scan(1,"10000001","20000001"),scan(2,"10000001","20000002")));
        String timestamp=String.valueOf(Instant.now().getEpochSecond());
        String nonce=UUID.randomUUID().toString();
        assertThatThrownBy(()->service.createTicket(CLIENT_ID,timestamp,nonce,signature(timestamp,nonce,"{}"),
                "POST",PATH,"{}","127.0.0.1",request))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(409));
        org.mockito.Mockito.verify(accessMapper,org.mockito.Mockito.never()).insertTicket(
                anyString(),anyString(),anyString(),anyBoolean(),anyString(),any(LocalDateTime.class),anyString());
    }

    @Test
    void shelfSelectorMustResolveOneEncounterAndRejectInvalidIdentity() throws Exception {
        var request=new ExternalArchiveTicketRequest();
        request.setExternalUserId("synthetic");
        request.setSjh("20000001");
        when(scanService.getFreshImageListByCode(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(List.of(scan(1,"10000001","20000001"),scan(2,"10000002","20000001")),
                        List.of(scan(3,null,"20000001")),
                        List.of(scan(4,"10000001","20000001"),scan(5,"010000001","020000001")));
        for (int i=0;i<2;i++) {
            String timestamp=String.valueOf(Instant.now().getEpochSecond());
            String nonce=UUID.randomUUID().toString();
            assertThatThrownBy(()->service.createTicket(CLIENT_ID,timestamp,nonce,signature(timestamp,nonce,"{}"),
                    "POST",PATH,"{}","127.0.0.1",request))
                    .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(409));
        }
        String timestamp=String.valueOf(Instant.now().getEpochSecond());
        String nonce=UUID.randomUUID().toString();
        var ticket=service.createTicket(CLIENT_ID,timestamp,nonce,signature(timestamp,nonce,"{}"),
                "POST",PATH,"{}","127.0.0.1",request);
        assertThat(ticket.grant().cases()).hasSize(2);
        assertThat(ticket.grant().allows("10000002","20000001")).isFalse();
        org.mockito.Mockito.verify(accessMapper).insertTicket(anyString(),anyString(),anyString(),anyBoolean(),
                anyString(),any(LocalDateTime.class),anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"disabled", "expired", "invalid-signature"})
    void rejectedCallerCannotStartTicketWork(String scenario) throws Exception {
        var request = new ExternalArchiveTicketRequest();
        request.setExternalUserId("synthetic");
        request.setBah("123");
        String body = objectMapper.writeValueAsString(request);
        String timestamp = Long.toString(Instant.now().minusSeconds("expired".equals(scenario) ? 3600 : 0).getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        String signed = signature(timestamp, nonce, body);
        if ("disabled".equals(scenario)) {
            properties.getClients().getFirst().setEnabled(false);
        }
        String supplied = "invalid-signature".equals(scenario) ? "invalid" : signed;
        assertThatThrownBy(() -> service.createTicket(
                CLIENT_ID, timestamp, nonce, supplied, "POST", PATH, body, "127.0.0.1", request))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(401));
        org.mockito.Mockito.verifyNoInteractions(accessMapper, scanService);
    }

    @Test
    void rejectsReplayedNonce() throws Exception {
        when(scanService.getFreshImageListByCode(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(List.of(scan(1, "1", "10")));
        when(accessMapper.insertNonce(anyString(), anyString(), any(LocalDateTime.class)))
                .thenReturn(1, 0);
        ExternalArchiveTicketRequest request = new ExternalArchiveTicketRequest();
        request.setExternalUserId("HIS-USER-1");
        request.setBah("1");

        String rawBody = "{}";
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        String signature = signature(timestamp, nonce, rawBody);

        service.createTicket(CLIENT_ID, timestamp, nonce, signature, "POST", PATH, rawBody, "127.0.0.1", request);
        assertThatThrownBy(() -> service.createTicket(
                CLIENT_ID, timestamp, nonce, signature, "POST", PATH, rawBody, "127.0.0.1", request
        ))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("nonce 已使用");
    }

    @Test
    void rejectsTicketWhenClientHasNoIpWhitelist() throws Exception {
        properties.getClients().get(0).setAllowedIps(List.of());
        ExternalArchiveTicketRequest request = new ExternalArchiveTicketRequest();
        request.setExternalUserId("HIS-USER-1");
        request.setBah("1");
        String rawBody = "{}";
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();

        assertThatThrownBy(() -> service.createTicket(
                CLIENT_ID, timestamp, nonce, signature(timestamp, nonce, rawBody), "POST", PATH, rawBody,
                "127.0.0.1", request
        ))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("白名单");
    }

    @Test
    void oldExplicitCredentialsWithoutMembershipEvidenceAreNeverRestored() throws Exception {
        var row = storedGrant(List.of());
        row.setGrantJson("{\"version\":2,\"cases\":[{\"bah\":\"11110000\",\"sjh\":\"771122\"}]}");
        when(accessMapper.consumeTicket(anyString())).thenReturn(row);
        when(accessMapper.findSession(anyString())).thenReturn(row);
        when(accessMapper.touchSession(anyString())).thenReturn(1);
        assertThatThrownBy(() -> service.requireSession("previous"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        assertThatThrownBy(() -> service.consumeTicket("old-ticket","127.0.0.1"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        verify(accessMapper, org.mockito.Mockito.never()).touchSession(anyString());
    }

    @Test
    void changedImageVersionOrDisabledClientInvalidatesBothTicketAndSession() throws Exception {
        var request = new ExternalArchiveTicketRequest();
        request.setExternalUserId("HIS-USER-10086");
        request.setBah("11110000");
        request.setSjh("771122");
        when(scanService.getFreshImageListByCode(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(List.of(scan(1, "11110000", "771122")));
        when(scanService.archiveExportRevision("11110000","771122",List.of(),1)).thenReturn("a".repeat(64));
        issueHistory(request);
        var json = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(accessMapper).insertTicket(anyString(),anyString(),anyString(),anyBoolean(),json.capture(),
                any(LocalDateTime.class),anyString());
        var row = storedGrant(List.of());
        row.setGrantJson(json.getValue());
        when(accessMapper.findSession(anyString())).thenReturn(row);
        when(accessMapper.consumeTicket(anyString())).thenReturn(row);
        when(accessMapper.touchSession(anyString())).thenReturn(1);
        assertThat(service.requireSession("current").allows("11110000","771122")).isTrue();
        properties.getClients().getFirst().setEnabled(false);
        assertThatThrownBy(() -> service.requireSession("disabled")).isInstanceOf(BusinessException.class);
        properties.getClients().getFirst().setEnabled(true);
        when(scanService.archiveExportRevision("11110000","771122",List.of(),1)).thenReturn("b".repeat(64));
        assertThatThrownBy(() -> service.requireSession("changed"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        assertThatThrownBy(() -> service.consumeTicket("unused","127.0.0.1"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        verify(accessMapper).touchSession(anyString());
        verify(accessMapper,org.mockito.Mockito.never()).insertSession(anyString(),anyString(),anyString(),
                anyBoolean(),anyString(),any(LocalDateTime.class),anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"missing", "empty", "key", "duplicate", "zero",
            "fraction", "overflow", "revision", "disabled", "client", "unavailable", "invalid"})
    void incompleteOrAmbiguousEvidenceCannotAuthorizeARead(String scenario) throws Exception {
        var item = new com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO("11110000", "771122", null, null, null);
        var row = storedGrant(List.of(item));
        var root = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(row.getGrantJson());
        var sources = root.withArray("sources");
        var stamp = (com.fasterxml.jackson.databind.node.ObjectNode) sources.get(0);
        switch (scenario) {
            case "missing" -> root.remove("sources");
            case "empty" -> sources.removeAll();
            case "key" -> stamp.put("key", "other");
            case "duplicate" -> {
                sources.add(stamp.deepCopy());
                root.withArray("cases").add(root.path("cases").get(0));
            }
            case "zero" -> stamp.put("count", 0);
            case "fraction" -> stamp.put("count", 1.5);
            case "overflow" -> stamp.put("count", Long.MAX_VALUE);
            case "revision" -> stamp.putNull("revision");
            case "disabled" -> properties.setEnabled(false);
            case "client" -> row.setClientId("unknown");
            case "unavailable", "invalid" -> when(scanService.archiveExportRevision("11110000", "771122", List.of(), 1))
                    .thenReturn("invalid".equals(scenario) ? "short" : null);
            default -> throw new AssertionError(scenario);
        }
        row.setGrantJson(objectMapper.writeValueAsString(root));
        when(accessMapper.findSession(anyString())).thenReturn(row);
        assertThatThrownBy(() -> service.requireSession("test"))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(401));
        verify(accessMapper, org.mockito.Mockito.never()).touchSession(anyString());
    }

    private ExternalArchiveStoredGrant storedGrant(List<com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO> cases) throws Exception {
        ExternalArchiveStoredGrant stored = new ExternalArchiveStoredGrant();
        stored.setClientId(CLIENT_ID);
        stored.setExternalUserId("HIS-USER-10086");
        stored.setAllowDownload(false);
        stored.setGrantJson(objectMapper.writeValueAsString(com.weepwood.imgapi.integration.ExternalScopeFixture.scope(cases)));
        stored.setExpiresAt(LocalDateTime.now().plusMinutes(2));
        return stored;
    }

    private Scan scan(int id, String bah, String sjh) {
        Scan scan = new Scan();
        scan.setId(id);
        scan.setBah(bah);
        scan.setSjh(sjh);
        scan.setFilename(id + ".jpg");
        return scan;
    }

    private String signature(String timestamp, String nonce, String body) throws Exception {
        String bodyHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8))
        );
        String canonical = "POST\n" + PATH + "\n" + timestamp + "\n" + nonce + "\n" + bodyHash;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
    }
}
