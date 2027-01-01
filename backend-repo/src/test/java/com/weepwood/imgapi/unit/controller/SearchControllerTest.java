package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.controller.SearchController;
import com.weepwood.imgapi.utils.AESUtil;
import com.weepwood.imgapi.dto.req.IdCardQueryRequest;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.service.SearchService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SearchController 搜索控制器测试")
class SearchControllerTest {

    @Mock
    private SearchService searchService;
    @Mock
    private HttpServletRequest mockRequest;

    @InjectMocks
    private SearchController controller;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(controller, "secretKey", "test-secret-key-32bytes!!");
    }

    @Nested
    @DisplayName("hello")
    class Hello {

        @Test
        @DisplayName("返回含 IP 的字符串")
        void returnsStringWithIp() {
            when(mockRequest.getRemoteAddr()).thenReturn("10.0.0.1");

            String result = controller.hello(mockRequest);
            assertThat(result).contains("10.0.0.1");
        }
    }

    @Nested
    @DisplayName("getBAHByIdCard (POST)")
    class GetBAHByIdCard {

        @Test
        @DisplayName("合法身份证号查询成功")
        void validIdCard() {
            Patient patient = new Patient();
            patient.setBah("00789508");
            patient.setName("张三");
            when(searchService.getBAHByID("123456199001011234")).thenReturn(List.of(patient));

            IdCardQueryRequest req = new IdCardQueryRequest();
            req.setIdCard("123456199001011234");
            Result<List<Patient>> r = controller.getBAHByIdCard(req);

            assertThat(r.getCode()).isEqualTo(200);
            assertThat(r.getData()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("getBAHByEncryptID")
    class GetBAHByEncryptID {

        @Test
        @DisplayName("时间戳超出窗口时拒绝，且不回显内部异常信息")
        void rejectsStaleTimestamp() {
            String stale = String.valueOf(Instant.now().minusSeconds(3600).getEpochSecond());

            Result<List<Patient>> r = controller.getBAHByEncryptID("bad-encrypted", "user", "iv", stale);

            assertThat(r.getCode()).isEqualTo(400);
            assertThat(r.getMessage()).isEqualTo("加密身份证查询参数无效");
            verifyNoInteractions(searchService);
        }

        @Test
        @DisplayName("非数字时间戳被拒绝，不再进入解密")
        void rejectsNonNumericTimestamp() {
            Result<List<Patient>> r = controller.getBAHByEncryptID("bad-encrypted", "user", "iv", "ts");

            assertThat(r.getCode()).isEqualTo(400);
            assertThat(r.getMessage()).isEqualTo("加密身份证查询参数无效");
            verifyNoInteractions(searchService);
        }

        @Test
        @DisplayName("时间戳在窗口内时进入解密，失败信息为通用文案")
        void decryptFailsWithGenericMessage() {
            String fresh = String.valueOf(Instant.now().getEpochSecond());

            Result<List<Patient>> r = controller.getBAHByEncryptID("bad-encrypted", "user", "iv", fresh);

            assertThat(r.getCode()).isEqualTo(400);
            assertThat(r.getMessage()).isEqualTo("加密身份证查询失败");
            verifyNoInteractions(searchService);
        }

        @Test
        @DisplayName("容差配置为 0 时关闭窗口校验")
        void toleratesDisabledWindow() {
            ReflectionTestUtils.setField(controller, "timestampToleranceSeconds", 0);

            Result<List<Patient>> r = controller.getBAHByEncryptID("bad-encrypted", "user", "iv", "0");

            assertThat(r.getCode()).isEqualTo(400);
            assertThat(r.getMessage()).isEqualTo("加密身份证查询失败");
            verifyNoInteractions(searchService);
        }
    }

    @Nested
    @DisplayName("getBAHByEncryptIDLegacy")
    class GetBAHByEncryptIDLegacy {

        @Test
        @DisplayName("默认停用：不进入解密、不查库，返回 410 并指路新接口")
        void disabledByDefault() {
            Result<List<Patient>> r = controller.getBAHByEncryptIDLegacy("any-cipher", "user", "iv");

            assertThat(r.getCode()).isEqualTo(410);
            assertThat(r.getMessage()).contains("已停用").contains("getBAHByEncryptID");
            verifyNoInteractions(searchService);
        }

        @Test
        @DisplayName("显式关闭开关时同样拒绝")
        void rejectsWhenExplicitlyDisabled() {
            ReflectionTestUtils.setField(controller, "legacyEncryptIdEnabled", false);

            Result<List<Patient>> r = controller.getBAHByEncryptIDLegacy("any-cipher", "user", "iv");

            assertThat(r.getCode()).isEqualTo(410);
            verifyNoInteractions(searchService);
        }

        @Test
        @DisplayName("开启后仍可服务旧调用方，解密失败走通用文案")
        void worksWhenExplicitlyEnabled() {
            ReflectionTestUtils.setField(controller, "legacyEncryptIdEnabled", true);

            Result<List<Patient>> r = controller.getBAHByEncryptIDLegacy("bad-encrypted", "user", "iv");

            assertThat(r.getCode()).isEqualTo(400);
            assertThat(r.getMessage()).isEqualTo("加密身份证查询失败");
            verifyNoInteractions(searchService);
        }
    }

    @Test
    void expiredAndDisabledLookupsDoNotInvokeDecryption() {
        try (var aes = org.mockito.Mockito.mockStatic(AESUtil.class)) {
            assertThat(controller.getBAHByEncryptID("synthetic", "caller", "iv", "0").getCode()).isEqualTo(400);
            assertThat(controller.getBAHByEncryptIDLegacy("synthetic", "caller", "iv").getCode()).isEqualTo(410);
            aes.verifyNoInteractions();
            verifyNoInteractions(searchService);
        }
    }

    @Test
    void invalidLegacyIdentityNeverReachesSearch() {
        assertThat(controller.getBAHByiDCard("invalid").getCode()).isEqualTo(400);
        verifyNoInteractions(searchService);
    }

    @Test
    void decryptedInvalidIdentityIsNotAQuery() {
        ReflectionTestUtils.setField(controller, "legacyEncryptIdEnabled", true);
        String now = String.valueOf(Instant.now().getEpochSecond());
        try (var aes = org.mockito.Mockito.mockStatic(AESUtil.class)) {
            aes.when(() -> AESUtil.decryptIdCard("test", "iv", "user", "test-secret-key-32bytes!!"))
                    .thenReturn(" ");
            aes.when(() -> AESUtil.decryptIdCardWithTimestamp("test", "iv", "user", now, "test-secret-key-32bytes!!"))
                    .thenReturn("invalid");
            assertThat(controller.getBAHByEncryptIDLegacy("test", "user", "iv").getCode()).isEqualTo(400);
            assertThat(controller.getBAHByEncryptID("test", "user", "iv", now).getCode()).isEqualTo(400);
            verifyNoInteractions(searchService);
        }
    }

    @Test
    void legacyPathPreservesExactFifteenDigitAndLowercaseX() {
        for (String id : List.of("000000000000000", "00000000000000000x")) {
            assertThat(controller.getBAHByiDCard(id).getCode()).isEqualTo(200);
            org.mockito.Mockito.verify(searchService).getBAHByID(id);
        }
    }

    @Test
    void archiveLookupRequiresSessionForBothIssueAndRestore() {
        var request = new IdCardQueryRequest();
        request.setIdCard("0".repeat(15));
        var actor = new AuthSession();
        actor.setId(123L);
        AuthContext.clear();
        try {
            assertThat(controller.getArchiveCasesByIdCard(request).getCode()).isEqualTo(401);
            assertThat(controller.getArchiveCasesByToken("synthetic").getCode()).isEqualTo(401);
            AuthContext.setCurrentUser(actor);
            assertThat(controller.getArchiveCasesByIdCard(request).getCode()).isEqualTo(401);
            assertThat(controller.getArchiveCasesByToken("synthetic").getCode()).isEqualTo(401);
            verifyNoInteractions(searchService);

            AuthContext.setCurrentUser(actor, "synthetic-session-a");
            String token = controller.getArchiveCasesByIdCard(request).getData().getToken();
            assertThat(controller.getArchiveCasesByToken(token).getCode()).isEqualTo(200);
            AuthContext.setCurrentUser(actor, "synthetic-session-b");
            assertThat(controller.getArchiveCasesByToken(token).getCode()).isEqualTo(400);
            org.mockito.Mockito.verify(searchService, org.mockito.Mockito.times(2)).getArchiveCasesByID(request.getIdCard());
            org.mockito.Mockito.verifyNoMoreInteractions(searchService);
        } finally {
            AuthContext.clear();
        }
    }
}
