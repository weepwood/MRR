package com.weepwood.imgapi.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.config.IntegrationProperties;
import com.weepwood.imgapi.dto.req.ExternalArchiveTicketRequest;
import com.weepwood.imgapi.dto.resp.BAHDataResponseDTO;
import com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO;
import com.weepwood.imgapi.entity.ExternalArchiveStoredGrant;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ExternalArchiveAccessMapper;
import com.weepwood.imgapi.security.ExternalArchiveGrant;
import com.weepwood.imgapi.security.ExternalArchiveGrant.Binding;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.SecretPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class ExternalArchiveAccessService {

    public static final String SESSION_COOKIE_NAME = "MRR_ARCHIVE_SESSION";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    // A v2 pair alone cannot establish which images were approved.
    private static final int EXPLICIT_SCOPE_VERSION = 4;
    private static final int HISTORY_SCOPE_VERSION = 3;
    private static final TypeReference<List<ExternalArchiveCaseDTO>> CASE_LIST_TYPE = new TypeReference<>() { };
    private static final Logger logger = LoggerFactory.getLogger(ExternalArchiveAccessService.class);

    @org.springframework.beans.factory.annotation.Value("${mrr.audit.external.strict-intent:false}")
    private boolean strictIntent;
    private final IntegrationProperties properties;
    private final ScanService scanService;
    private final ExternalArchiveAccessMapper accessMapper;
    private final ObjectMapper objectMapper;
    private final ArchiveHistoryService history;

    public ExternalArchiveAccessService(
            IntegrationProperties properties,
            ScanService scanService,
            ExternalArchiveAccessMapper accessMapper,
            ObjectMapper objectMapper,
            ArchiveHistoryService history
    ) {
        this.history = history;
        this.properties = properties;
        this.scanService = scanService;
        this.accessMapper = accessMapper;
        this.objectMapper = objectMapper;
    }

    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public IssuedTicket createTicket(
            String clientId,
            String timestamp,
            String nonce,
            String signature,
            String method,
            String path,
            String rawBody,
            String clientIp,
            ExternalArchiveTicketRequest request
    ) {
        if (request == null) {
            throw new BusinessException(400, "请求体不能为空");
        }
        IntegrationProperties.Client client = authenticateClient(
                clientId, timestamp, nonce, signature, method, path, rawBody, clientIp
        );
        validateExternalUser(request.getExternalUserId());
        strictAudit(client.getClientId(),request.getExternalUserId().trim(),null,null,"TICKET_CREATE",null,clientIp);
        Scope scope = requestedScope(client, request);
        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(properties.getTicketTtlSeconds());
        long expiresAtMillis = toEpochMillis(expiresAt);
        ExternalArchiveGrant grant = new ExternalArchiveGrant(
                client.getClientId(),
                request.getExternalUserId().trim(),
                request.isAllowDownload(),
                expiresAtMillis,
                scope.cases(), scope.bindings()
        );

        String ticket = randomToken();
        if(accessMapper.insertTicket(
                sha256Hex(ticket),
                grant.clientId(),
                grant.externalUserId(),
                grant.allowDownload(),
                serializeScope(grant, scope.sources()),
                expiresAt,
                clientIp
        )!=1) throw new BusinessException(503,"外部访问票据暂不可用");
        strictTerminal(grant,"TICKET_CREATE",clientIp,"archives="+grant.cases().size()+(grant.history().isEmpty() ? "" : ",scope=HISTORY"));
        return new IssuedTicket(ticket, grant, properties.getTicketTtlSeconds());
    }

    @Transactional(rollbackFor = Exception.class)
    public IssuedSession consumeTicket(String ticket, String clientIp) {
        if (!StringUtils.hasText(ticket)) {
            throw new BusinessException(400, "ticket 不能为空");
        }
        ExternalArchiveStoredGrant stored = accessMapper.consumeTicket(sha256Hex(ticket.trim()));
        if (stored == null) {
            throw new BusinessException(401, "访问票据无效、已使用或已过期");
        }

        strictAudit(stored.getClientId(),stored.getExternalUserId(),null,null,"SESSION_CREATE",null,clientIp);
        Scope scope = storedScope(stored);
        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(properties.getSessionTtlSeconds());
        ExternalArchiveGrant sessionGrant = new ExternalArchiveGrant(
                stored.getClientId(),
                stored.getExternalUserId(),
                Boolean.TRUE.equals(stored.getAllowDownload()),
                toEpochMillis(expiresAt),
                scope.cases(), scope.bindings()
        );

        String sessionToken = randomToken();
        if(accessMapper.insertSession(
                sha256Hex(sessionToken),
                sessionGrant.clientId(),
                sessionGrant.externalUserId(),
                sessionGrant.allowDownload(),
                stored.getGrantJson(), // carry the original evidence forward, never rebase on today's images
                expiresAt,
                clientIp
        )!=1) throw new BusinessException(503,"外部访问会话暂不可用");
        strictTerminal(sessionGrant,"SESSION_CREATE",clientIp,"expiresIn="+properties.getSessionTtlSeconds());
        return new IssuedSession(sessionToken, sessionGrant, properties.getSessionTtlSeconds());
    }

    public ExternalArchiveGrant requireSession(String sessionToken) {
        if (!StringUtils.hasText(sessionToken)) {
            throw new BusinessException(401, "外部影像会话不存在");
        }
        String sessionHash = sha256Hex(sessionToken.trim());
        ExternalArchiveStoredGrant stored = accessMapper.findSession(sessionHash);
        if (stored == null) {
            throw new BusinessException(401, "外部影像会话已过期或已退出");
        }
        ExternalArchiveGrant grant = toGrant(stored);
        // A concurrent revocation/expiry between SELECT and UPDATE must deny this request.
        if (accessMapper.touchSession(sessionHash) != 1) {
            throw new BusinessException(401, "外部影像会话已过期或已退出");
        }
        return grant;
    }

    /** Keep the cookie itself out of asynchronous callbacks. No last-access update during transfer. */
    public String deliveryReference(String token) {
        if (!StringUtils.hasText(token)) throw new BusinessException(401, "外部影像会话不存在");
        return sha256Hex(token.trim());
    }

    public void requireDelivery(String reference, ExternalArchiveGrant expected) {
        var row = accessMapper.findSession(reference);
        if (row == null || !expected.equals(toGrant(row))) {
            throw new BusinessException(401, "外部影像会话已失效，请重新申请票据");
        }
    }

    public void revokeSession(String sessionToken) {
        if (StringUtils.hasText(sessionToken)) {
            String hash = sha256Hex(sessionToken.trim());
            int updated = accessMapper.revokeSession(hash);
            // Zero rows can mean a concurrent logout. Only accept it if the session is inactive.
            if (updated != 1 && (updated != 0 || accessMapper.findSession(hash) != null)) {
                throw new BusinessException(503, "外部影像会话退出未确认，请重试");
            }
        }
    }

    public List<BAHDataResponseDTO> loadImages(ExternalArchiveGrant grant, String bah, String sjh) {
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String normalizedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        if (!grant.allows(normalizedBah, normalizedSjh)) {
            throw new BusinessException(403, "当前外部会话无权访问该病案");
        }

        List<Scan> scans = scanService.getFreshImageListByCode(
                normalizedBah,
                MedicalRecordCodeUtils.toSearchTerm(bah),
                normalizedSjh,
                MedicalRecordCodeUtils.toSearchTerm(sjh)
        );
        List<BAHDataResponseDTO> result = new ArrayList<>(scans.size());
        for (Scan scan : scans) {
            if (!ExternalArchiveGrant.keyOf(normalizedBah, normalizedSjh).equals(ExternalArchiveGrant.keyOf(scan.getBah(), scan.getSjh()))) {
                continue;
            }
            if (!grant.history().isEmpty() && !grant.allows(scan)) {
                throw new BusinessException(409, "影像与授权主档不一致，请核实归属");
            }
            BAHDataResponseDTO dto = new BAHDataResponseDTO();
            dto.setId(scan.getId());
            dto.setFilename(scan.getFilename());
            dto.setBtype(scan.getBtype());
            dto.setPages(scan.getPages());
            dto.setUploadDate(scan.getUploadDate());
            dto.setUploadFlag(scan.getUploadFlag());
            dto.setBah(MedicalRecordCodeUtils.normalize(scan.getBah()));
            dto.setSjh(MedicalRecordCodeUtils.normalize(scan.getSjh()));
            dto.setImg_url("/api/v1/external/archive/image/" + scan.getId());
            dto.setOssUrl(null);
            result.add(dto);
        }
        return result;
    }

    /** External disclosure requires a confirmed dedicated ledger entry before opening the source.
     * The optional experimental credential INTENT remains disabled by default. */
    public void requireAuditIntent(ExternalArchiveGrant grant,String bah,String sjh,String action,Integer imageId,String clientIp){
        if(grant!=null)writeAuditIntent(grant.clientId(),grant.externalUserId(),bah,sjh,action,imageId,clientIp);
    }

    public void recordContextOutcome(ExternalArchiveGrant grant,String ip,String requestId){
        recordAudit(grant,null,null,"SESSION_CONTEXT",null,ip,null,requestId,"SUCCESS",null);
    }
    public void auditRevocationIntent(ExternalArchiveGrant grant,String ip){
        try{requireAuditIntent(grant,null,null,"SESSION_LOGOUT",null,ip);}
        catch(BusinessException ignored){logger.error("External revocation audit unavailable; preserving security revocation");}
    }

    // Credentials and their committed issuance facts are atomic; no optional flag can waive this.
    private void strictTerminal(ExternalArchiveGrant grant,String action,String ip,String detail){
        try{
            String trace=trustedTrace();
            if(trace==null||accessMapper.insertAccessLog(grant.clientId(),grant.externalUserId(),null,null,action,null,
                    truncate(ip,64),null,"SUCCESS",trace,detail)!=1)throw new IllegalStateException("External terminal not confirmed");
        }catch(RuntimeException e){
            logger.warn("External transactional terminal rejected: type={}",e.getClass().getSimpleName());
            throw new BusinessException(503,"外部医疗审计暂不可用");
        }
    }

    private String trustedTrace(){
        if(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attrs
                &&attrs.getRequest().getAttribute("requestId") instanceof String id)return id;
        return null;
    }

    private void strictAudit(String client,String user,String bah,String sjh,String action,Integer imageId,String ip){
        if(strictIntent)writeAuditIntent(client,user,bah,sjh,action,imageId,ip);
    }

    private void writeAuditIntent(String client,String user,String bah,String sjh,String action,Integer imageId,String ip){
        String trace=trustedTrace();
        try{
            if(trace==null||accessMapper.insertAccessLog(client,user,blankToNull(MedicalRecordCodeUtils.normalizeOrEmpty(bah)),
                    blankToNull(MedicalRecordCodeUtils.normalizeOrEmpty(sjh)),action,imageId,
                    truncate(ip,64),null,"INTENT",trace,null)!=1)throw new IllegalStateException("External audit intent not confirmed");
        }catch(RuntimeException e){
            logger.warn("External audit intent rejected: type={}",e.getClass().getSimpleName());
            throw new BusinessException(503,"外部医疗审计暂不可用");
        }
    }

    public void recordAudit(
            ExternalArchiveGrant grant,
            String bah,
            String sjh,
            String action,
            Integer imageId,
            String clientIp,
            String ignoredUserAgent,
            String requestId,
            String result,
            String detail
    ) {
        if (grant == null) {
            return;
        }
        // Strict credentials and their terminal audit commit atomically in the service transaction.
        if("TICKET_CREATE".equals(action)||"SESSION_CREATE".equals(action))return;
        try {
            if(accessMapper.insertAccessLog(
                    grant.clientId(),
                    grant.externalUserId(),
                    blankToNull(MedicalRecordCodeUtils.normalizeOrEmpty(bah)),
                    blankToNull(MedicalRecordCodeUtils.normalizeOrEmpty(sjh)),
                    truncate(action, 64),
                    imageId,
                    truncate(clientIp, 64),
                    null, // 与授权事件一致，不持久化客户端提供的浏览器标识。
                    truncate(result, 20),
                    truncate(requestId, 128),
                    truncate(detail, 500)
            )!=1) throw new IllegalStateException("External audit outcome not confirmed");
        } catch (RuntimeException exception) {
            logger.error("Failed to persist external archive audit log: errorType={}", exception.getClass().getSimpleName());
        }
    }

    private IntegrationProperties.Client authenticateClient(
            String clientId,
            String timestamp,
            String nonce,
            String signature,
            String method,
            String path,
            String rawBody,
            String clientIp
    ) {
        if (!properties.isEnabled()) {
            throw new BusinessException(503, "外部系统集成未启用");
        }
        if (!StringUtils.hasText(clientId) || !StringUtils.hasText(timestamp)
                || !StringUtils.hasText(nonce) || !StringUtils.hasText(signature)) {
            throw new BusinessException(401, "缺少外部系统签名请求头");
        }

        IntegrationProperties.Client client = properties.getClients().stream()
                .filter(IntegrationProperties.Client::isEnabled)
                .filter(item -> clientId.trim().equals(item.getClientId()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(401, "外部系统客户端无效"));
        if (!StringUtils.hasText(client.getSecret()) || SecretPolicy.isPlaceholder(client.getSecret())) {
            // 模板占位值是公开的：按未配置处理，避免任何人用已知值签发调阅票据。
            throw new BusinessException(503, "外部系统客户端密钥未配置");
        }
        if (!isIpAllowed(client, clientIp)) {
            throw new BusinessException(403, "当前来源 IP 不在外部系统白名单中");
        }

        long requestEpochSeconds;
        try {
            requestEpochSeconds = Long.parseLong(timestamp.trim());
            if (requestEpochSeconds > 10_000_000_000L) {
                requestEpochSeconds /= 1000L;
            }
        } catch (NumberFormatException exception) {
            throw new BusinessException(401, "时间戳格式无效");
        }
        long difference = Math.abs(Instant.now().getEpochSecond() - requestEpochSeconds);
        if (difference > properties.getTimestampToleranceSeconds()) {
            throw new BusinessException(401, "签名时间戳已过期");
        }

        String bodyHash = sha256Hex(rawBody == null ? "" : rawBody);
        String canonical = method.toUpperCase(Locale.ROOT) + "\n"
                + path + "\n"
                + timestamp.trim() + "\n"
                + nonce.trim() + "\n"
                + bodyHash;
        String expectedHex = hmacSha256Hex(client.getSecret(), canonical);
        String supplied = signature.trim().replaceFirst("(?i)^sha256=", "").toLowerCase(Locale.ROOT);
        if (!constantTimeEquals(expectedHex, supplied)) {
            throw new BusinessException(401, "外部系统签名无效");
        }

        accessMapper.deleteExpiredNonces();
        int inserted = accessMapper.insertNonce(
                client.getClientId(),
                sha256Hex(nonce.trim()),
                LocalDateTime.now().plusSeconds(properties.getTimestampToleranceSeconds() * 2L)
        );
        if (inserted == 0) {
            throw new BusinessException(409, "签名 nonce 已使用");
        }
        return client;
    }

    private record SourceStamp(String key, int count, String revision) {}
    private record Scope(List<ExternalArchiveCaseDTO> cases, List<Binding> bindings, List<SourceStamp> sources) {}

    private SourceStamp stamp(ExternalArchiveCaseDTO item, int count) {
        String revision = scanService.archiveExportRevision(item.getBah(), item.getSjh(), List.of(), count);
        if (count <= 0 || revision == null || !revision.matches("[0-9a-f]{64}")) {
            throw new BusinessException(409, "无法核实病案影像范围，请重新申请票据");
        }
        return new SourceStamp(ExternalArchiveGrant.keyOf(item.getBah(), item.getSjh()), count, revision);
    }

    private Scope requestedScope(IntegrationProperties.Client client, ExternalArchiveTicketRequest request) {
        if (request.getScope() == null) return resolveCases(request);
        boolean historyRequested = "HISTORY".equals(request.getScope());
        if (!historyRequested && !"CURRENT".equals(request.getScope())) {
            throw new BusinessException(400, "不支持的病案调阅范围");
        }
        if (!safeList(request.getBahs()).isEmpty() || !safeList(request.getSjhs()).isEmpty()
                || !safeList(request.getArchives()).isEmpty() || request.getIdCard() != null) {
            throw new BusinessException(400, "指定调阅范围时不能混用其他检索条件");
        }
        if (!historyRequested) return resolveCases(request);
        if (!client.isHistoryEnabled()) throw new BusinessException(403, "该客户端未获历史病案调阅权限");
        if (request.isAllowDownload() || request.getBah() != null) {
            throw new BusinessException(400, "历史调阅仅允许单个上架号和只读权限");
        }
        return historyScope(request.getSjh());
    }

    private Scope historyScope(String sjh) {
        var rows = history.history(sjh, properties.getMaxArchivesPerTicket());
        if (rows.isEmpty()) throw new BusinessException(409, "无法确认患者归属，请核实上架号和身份证号");
        var bindings = rows.stream().map(row -> new Binding(row.archiveId(), row.patientId(), row.revision(),
                row.bah(), row.sjh())).toList();
        var cases = rows.stream().map(row -> new ExternalArchiveCaseDTO(row.bah(), row.sjh(), row.name(),
                row.department(), row.admissionTime())).toList();
        return new Scope(cases, bindings, List.of());
    }

    private Scope resolveCases(ExternalArchiveTicketRequest request) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        LinkedHashMap<String, ExternalArchiveCaseDTO> resolved = new LinkedHashMap<>();

        // Candidate discovery is not an authority to issue an external disclosure grant.
        // Reject the entire request, including mixed selectors, until encounter authority is verified.
        if (StringUtils.hasText(request.getIdCard())) {
            throw new BusinessException(400, "外部身份证授权暂不可用，请由调用方核实住院记录后提供明确病案号及上架号");
        }

        if (StringUtils.hasText(request.getBah()) || StringUtils.hasText(request.getSjh())) {
            resolveSelector(resolved, counts, request.getBah(), request.getSjh());
        }
        safeList(request.getBahs()).forEach(value -> resolveSelector(resolved, counts, value, null));
        safeList(request.getSjhs()).forEach(value -> resolveSelector(resolved, counts, null, value));
        safeList(request.getArchives()).forEach(value -> {
            if (value != null) {
                resolveSelector(resolved, counts, value.getBah(), value.getSjh());
            }
        });

        if (resolved.isEmpty()) {
            throw new BusinessException(404, "未根据外部请求定位到可访问的影像病案");
        }
        if (resolved.size() > properties.getMaxArchivesPerTicket()) {
            throw new BusinessException(400, "单次票据最多允许访问 " + properties.getMaxArchivesPerTicket() + " 份病案");
        }
        var stamps = resolved.entrySet().stream().map(e -> stamp(e.getValue(), counts.get(e.getKey()))).toList();
        return new Scope(List.copyOf(resolved.values()), List.of(), stamps);
    }

    private void resolveSelector(Map<String, ExternalArchiveCaseDTO> resolved, Map<String, Integer> counts,
                                 String rawBah, String rawSjh) {
        validateCodeIfPresent(rawBah, "病案号");
        validateCodeIfPresent(rawSjh, "上架号");
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(rawBah);
        String normalizedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(rawSjh);
        if (normalizedBah.isEmpty() && normalizedSjh.isEmpty()) {
            return;
        }
        if (MedicalRecordCodeUtils.requiresSjhForBah(normalizedBah) && normalizedSjh.isEmpty()) {
            throw new BusinessException(400, "病案号大于等于 10000000 时必须在 archives 中同时提供上架号");
        }

        List<Scan> scans = scanService.getFreshImageListByCode(
                normalizedBah,
                MedicalRecordCodeUtils.toSearchTerm(rawBah),
                normalizedSjh,
                MedicalRecordCodeUtils.toSearchTerm(rawSjh)
        );
        if (scans.isEmpty()) {
            throw new BusinessException(404, "未找到病案：bah=" + normalizedBah + ", sjh=" + normalizedSjh);
        }
        String matchedIdentity = null;
        for (Scan scan : scans) {
            String bahKey=MedicalRecordCodeUtils.toSearchTerm(scan.getBah());
            String shelfKey=MedicalRecordCodeUtils.toSearchTerm(scan.getSjh());
            // Do not widen a signed selector if a repository returns unexpected rows.
            if ((!normalizedBah.isEmpty() && !MedicalRecordCodeUtils.toSearchTerm(normalizedBah).equals(bahKey))
                    || (!normalizedSjh.isEmpty() && !MedicalRecordCodeUtils.toSearchTerm(normalizedSjh).equals(shelfKey))
                    || !isExplicitIdentity(bahKey,shelfKey)) {
                throw new BusinessException(409, "病案查询结果与明确授权条件冲突，请重新核实");
            }
            String identity = bahKey + ":" + shelfKey;
            if (matchedIdentity != null && !matchedIdentity.equals(identity)) {
                throw new BusinessException(409, "单个授权条件匹配到不同住院编号，请重新核实");
            }
            matchedIdentity = identity;
            counts.put(ExternalArchiveGrant.keyOf(scan.getBah(), scan.getSjh()), scans.size());
            addCase(resolved, new ExternalArchiveCaseDTO(scan.getBah(), scan.getSjh(), null, null, null));
            if (resolved.size() > properties.getMaxArchivesPerTicket()) {
                throw new BusinessException(400, "单次票据最多允许访问 " + properties.getMaxArchivesPerTicket() + " 份病案");
            }
        }
    }

    private void addCase(Map<String, ExternalArchiveCaseDTO> resolved, ExternalArchiveCaseDTO item) {
        String bah = MedicalRecordCodeUtils.normalizeOrEmpty(item.getBah());
        String sjh = MedicalRecordCodeUtils.normalizeOrEmpty(item.getSjh());
        if (bah.isEmpty() && sjh.isEmpty()) {
            return;
        }
        item.setBah(bah);
        item.setSjh(sjh);
        resolved.putIfAbsent(ExternalArchiveGrant.keyOf(bah, sjh), item);
    }

    private ExternalArchiveGrant toGrant(ExternalArchiveStoredGrant stored) {
        Scope scope = storedScope(stored);
        return new ExternalArchiveGrant(
                stored.getClientId(),
                stored.getExternalUserId(),
                Boolean.TRUE.equals(stored.getAllowDownload()),
                toEpochMillis(stored.getExpiresAt()),
                scope.cases(), scope.bindings()
        );
    }

    private String serializeScope(ExternalArchiveGrant grant, List<SourceStamp> sources) {
        try {
            // No demographics or document numbers in the persisted history grant.
            return objectMapper.writeValueAsString(grant.history().isEmpty()
                    ? Map.of("version", EXPLICIT_SCOPE_VERSION, "cases", grant.cases(), "sources", sources)
                    : Map.of("version", HISTORY_SCOPE_VERSION, "bindings", grant.history()));
        } catch (Exception exception) {
            throw new IllegalStateException("无法序列化外部影像授权范围", exception);
        }
    }

    private Scope storedScope(ExternalArchiveStoredGrant stored) {
        try {
            var envelope=objectMapper.readTree(stored.getGrantJson());
            if (envelope != null && envelope.path("version").isIntegralNumber()
                    && envelope.path("version").canConvertToInt()
                    && envelope.path("version").intValue() == HISTORY_SCOPE_VERSION) {
                if (!properties.isEnabled() || !Boolean.FALSE.equals(stored.getAllowDownload())
                        || properties.getClients().stream().noneMatch(c -> c.isEnabled() && c.isHistoryEnabled()
                            && stored.getClientId().equals(c.getClientId()))
                        || !envelope.path("bindings").isArray() || envelope.path("bindings").isEmpty()
                        || envelope.path("bindings").size() > properties.getMaxArchivesPerTicket()) {
                    throw new IllegalArgumentException("invalid history scope");
                }
                List<Binding> saved = objectMapper.convertValue(envelope.get("bindings"), new TypeReference<>() {});
                // Re-evaluate the anchor and exact document equality on every redemption and access.
                Scope current = historyScope(saved.getFirst().sjh());
                if (!current.bindings().equals(saved)) throw new IllegalArgumentException("history changed");
                return current;
            }
            // Pre-cutover arrays have no provenance. Never treat them as explicit scopes.
            if (envelope==null || !envelope.isObject()
                    || !envelope.path("version").isIntegralNumber()
                    || !envelope.path("version").canConvertToInt()
                    || envelope.path("version").intValue()!=EXPLICIT_SCOPE_VERSION
                    || !envelope.path("cases").isArray()) {
                throw new IllegalArgumentException("unrecognized scope version");
            }
            List<ExternalArchiveCaseDTO> cases=objectMapper.convertValue(envelope.path("cases"),CASE_LIST_TYPE);
            if (!properties.isEnabled() || properties.getClients().stream().noneMatch(c ->
                    c.isEnabled() && stored.getClientId().equals(c.getClientId()))
                    || !envelope.path("sources").isArray() || envelope.path("sources").size() != cases.size()
                    || cases.isEmpty() || cases.size()>properties.getMaxArchivesPerTicket()
                    || cases.stream().anyMatch(item->item==null
                       || !isExplicitIdentity(MedicalRecordCodeUtils.toSearchTerm(item.getBah()),
                           MedicalRecordCodeUtils.toSearchTerm(item.getSjh())))) {
                throw new IllegalArgumentException("invalid explicit scope");
            }
            List<SourceStamp> sources = new ArrayList<>();
            var seen = new java.util.HashSet<String>();
            for (int i = 0; i < cases.size(); i++) {
                var item = cases.get(i);
                var node = envelope.get("sources").get(i);
                String key = ExternalArchiveGrant.keyOf(item.getBah(), item.getSjh());
                if (!seen.add(key) || !key.equals(node.path("key").textValue())
                        || !node.path("count").isIntegralNumber() || !node.path("count").canConvertToInt()
                        || node.path("count").intValue() <= 0 || !node.path("revision").isTextual()) {
                    throw new IllegalArgumentException("invalid source evidence");
                }
                SourceStamp current = stamp(item, node.get("count").intValue());
                if (!current.revision().equals(node.get("revision").textValue())) {
                    throw new IllegalArgumentException("archive membership changed");
                }
                sources.add(current);
            }
            return new Scope(List.copyOf(cases), List.of(), List.copyOf(sources));
        } catch (Exception exception) {
            // No raw grant contents or patient identifiers in diagnostics.
            throw new BusinessException(401,"外部授权范围已失效，请使用明确病案条件重新申请票据");
        }
    }

    private static boolean isExplicitIdentity(String bahKey,String shelfKey) {
        return bahKey.matches("[1-9][0-9]*")
                && (shelfKey.matches("[1-9][0-9]*")
                    || (shelfKey.isEmpty() && !MedicalRecordCodeUtils.requiresSjhForBah(bahKey)));
    }

    private void validateExternalUser(String externalUserId) {
        if (!StringUtils.hasText(externalUserId)) {
            throw new BusinessException(400, "externalUserId 不能为空");
        }
        String value = externalUserId.trim();
        if (value.length() > 128 || value.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(400, "externalUserId 格式无效");
        }
    }

    private void validateCodeIfPresent(String code, String label) {
        if (StringUtils.hasText(code) && (!MedicalRecordCodeUtils.isSupportedNumericCode(code)
                || "0".equals(MedicalRecordCodeUtils.toSearchTerm(code)))) {
            throw new BusinessException(400, label + "必须是 1-8 位正整数数字");
        }
    }

    private boolean isIpAllowed(IntegrationProperties.Client client, String clientIp) {
        List<String> allowedIps = client.getAllowedIps();
        // ADR-0003：启用外部集成必须显式配置 IP 白名单。空白名单按拒绝处理（fail-closed），
        // 避免漏配 allowed-ips 时任意来源都能用签名密钥换取调阅票据。
        if (allowedIps == null || allowedIps.isEmpty()) {
            return false;
        }
        return allowedIps.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .anyMatch(value -> "*".equals(value) || value.equals(clientIp));
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private String hmacSha256Hex(String secret, String value) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", exception);
        }
    }

    private boolean constantTimeEquals(String expected, String supplied) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                supplied.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private long toEpochMillis(LocalDateTime value) {
        return value.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private String blankToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private <T> List<T> safeList(List<T> value) {
        return value == null ? List.of() : value;
    }

    public record IssuedTicket(String token, ExternalArchiveGrant grant, int expiresIn) {
    }

    public record IssuedSession(String token, ExternalArchiveGrant grant, int expiresIn) {
    }
}
