package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.config.ImageDeliveryProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.dto.resp.BAHDataResponseDTO;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.SystemSettingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("ImageUrlService 图片 URL 构建服务测试")
@ExtendWith(MockitoExtension.class)
class ImageUrlServiceTest {

    @Mock
    private OssService ossService;

    @Mock
    private SystemSettingService systemSettingService;

    private ImageUrlService service;
    private ImageProperties props;
    private Method determineImageUrlMethod;

    @BeforeEach
    void setUp() throws Exception {
        props = new ImageProperties();
        props.setServerUrlDefault("http://default");
        props.setServerUrlBa03("http://ba03");
        props.setServerUrlBa02("http://ba02");
        props.setServerUrlBa01("http://ba01");
        props.setUrl("http://url-default");
        service = new ImageUrlService(props, ossService, systemSettingService);

        determineImageUrlMethod = ImageUrlService.class.getDeclaredMethod("determineImageUrl", String.class);
        determineImageUrlMethod.setAccessible(true);
    }

    @Test
    @DisplayName("网关模式 — 只返回内容网关地址，不下发影像源地址，也不生成 OSS 预签名")
    void gatewayModeReturnsOnlyContentGatewayUrls() {
        ImageDeliveryProperties delivery = new ImageDeliveryProperties();
        delivery.setMode(ImageDeliveryProperties.Mode.GATEWAY);
        ImageUrlService gateway = new ImageUrlService(props, ossService, systemSettingService, delivery);
        Scan scan = new Scan();
        scan.setId(42);
        scan.setBah("123");
        scan.setBrxh("7");
        scan.setFolder("24.04.30");
        scan.setFilename("0001.jpg");
        scan.setOssUrl("records/2024/0001.jpg");

        List<BAHDataResponseDTO> items = gateway.toDtoList(List.of(scan));

        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.getImg_url()).isEqualTo("/api/v1/img/content/42");
            assertThat(item.getOssUrl()).isNull();
        });
        assertThat(gateway.buildDeliveryUrl(scan)).isEqualTo("/api/v1/img/content/42");
        verifyNoInteractions(ossService, systemSettingService);
    }

    @Test
    @DisplayName("网关模式 — 缺少记录 ID 时不构造地址")
    void gatewayModeWithoutIdReturnsNull() {
        assertThat(ImageUrlService.contentGatewayUrl(null)).isNull();
        assertThat(ImageUrlService.contentGatewayUrl(0)).isNull();
    }

    @Test
    @DisplayName("默认直连模式 — 单图地址与 buildPreferredImageUrl 一致")
    void directModeDeliveryUrlMatchesPreferredUrl() {
        Scan scan = new Scan();
        scan.setId(42);
        scan.setBah("123");
        scan.setBrxh("42");
        scan.setFilename("page.jpg");
        when(systemSettingService.getSetting(ImageUrlService.IMAGE_SOURCE_SETTING_KEY)).thenReturn("local");

        assertThat(service.isGatewayDelivery()).isFalse();
        assertThat(service.buildDeliveryUrl(scan)).isEqualTo("http://default/42-123/page.jpg");
    }

    @Test
    @DisplayName("normalizeCode — 保留原始编号")
    void normalizeCode_preservesOriginal() {
        assertThat(ImageUrlService.normalizeCode("123")).isEqualTo("123");
        assertThat(ImageUrlService.normalizeCode("12345678")).isEqualTo("12345678");
        assertThat(ImageUrlService.normalizeCode(null)).isEmpty();
        assertThat(ImageUrlService.normalizeCode("")).isEmpty();
    }

    @Test
    void shortBahUsesBrxhAndOriginalDirectoryName() {
        Scan scan = new Scan();
        scan.setBah("123");
        scan.setBrxh("42");
        scan.setFilename("page.jpg");
        assertThat(service.buildImageUrl(scan)).isEqualTo("http://default/42-123/page.jpg");
        scan.setBah("9999999");
        assertThat(service.buildImageUrl(scan)).isEqualTo("http://default/42-9999999/page.jpg");
    }

    @Test
    @DisplayName("normalizeCode — 非纯数字不补零")
    void normalizeCode_nonNumericShouldNotPad() {
        assertThat(ImageUrlService.normalizeCode("ABC")).isEqualTo("ABC");
    }

    @Test
    @DisplayName("extractYearMonth — 从日期文件夹提取年月")
    void extractYearMonth_shouldExtract() {
        assertThat(ImageUrlService.extractYearMonth("2026.06.05")).isEqualTo("2026.06");
        assertThat(ImageUrlService.extractYearMonth("2025.08")).isEqualTo("2025.08");
    }

    @Test
    @DisplayName("extractYearMonth — null 抛异常")
    void extractYearMonth_nullShouldThrow() {
        assertThatThrownBy(() -> ImageUrlService.extractYearMonth(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("extractYearMonth — 格式错误抛异常")
    void extractYearMonth_invalidFormatShouldThrow() {
        assertThatThrownBy(() -> ImageUrlService.extractYearMonth("nodot"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("determineImageUrl — null 或空白返回默认")
    void determineImageUrl_nullOrBlank_returnsDefault() throws Exception {
        assertThat(determineImageUrlMethod.invoke(service, (String) null)).isEqualTo("http://default");
        assertThat(determineImageUrlMethod.invoke(service, "")).isEqualTo("http://default");
        assertThat(determineImageUrlMethod.invoke(service, "   ")).isEqualTo("http://default");
    }

    @Test
    @DisplayName("determineImageUrl — 精确匹配 baImg03")
    void determineImageUrl_exactMatchReturnsBa03() throws Exception {
        assertThat(determineImageUrlMethod.invoke(service, "2026.06.05")).isEqualTo("http://ba03");
    }

    @Test
    @DisplayName("determineImageUrl — 按年月匹配 baImg02")
    void determineImageUrl_yearMonthMatchReturnsBa02() throws Exception {
        assertThat(determineImageUrlMethod.invoke(service, "2026.01.15")).isEqualTo("http://ba02");
    }

    @Test
    @DisplayName("determineImageUrl — 分段服务器未配置时回退默认地址")
    void determineImageUrl_blankSegmentServerFallsBackToDefault() throws Exception {
        props.setServerUrlBa01(" ");

        assertThat(determineImageUrlMethod.invoke(service, "24.04.07")).isEqualTo("http://url-default");
    }

    @Test
    @DisplayName("determineImageUrl — 无匹配时回退默认")
    void determineImageUrl_noMatchFallsBackToDefault() throws Exception {
        assertThat(determineImageUrlMethod.invoke(service, "2099.01.01")).isEqualTo("http://url-default");
    }

    @Test
    @DisplayName("后台导出使用与页面相同的 BA01 Nginx 路径")
    void buildImageUrlForExportUsesNginxStaticPath() {
        props.setServerUrlBa01("http://127.0.0.1:8005/ba-img-01/");
        PathDO image = new PathDO(
                13,
                "24.04.07",
                "0013.jpg",
                "666666",
                "00789124",
                null,
                "AUTO",
                null,
                null,
                null,
                null);

        assertThat(service.buildImageUrl(image)).isEqualTo(
                "http://127.0.0.1:8005/ba-img-01/24.04/24.04.07/666666-00789124/0013.jpg");
    }

    @Test
    @DisplayName("图片来源未配置时默认使用本地")
    void preferredUrl_defaultsToLocal() {
        Scan scan = sampleScan();

        assertThat(service.getEffectiveImageSource()).isEqualTo(ImageUrlService.IMAGE_SOURCE_LOCAL);
        assertThat(service.buildPreferredImageUrl(scan))
                .isEqualTo("http://url-default/25.03/25.03.15/605746-00789508/page.jpg");
        verifyNoInteractions(ossService);
    }

    @Test
    @DisplayName("OSS 模式使用签名地址")
    void preferredUrl_usesOssWhenConfigured() {
        Scan scan = sampleScan();
        when(systemSettingService.getSetting(ImageUrlService.IMAGE_SOURCE_SETTING_KEY)).thenReturn("oss");
        when(ossService.generatePresignedUrl("archive/page.jpg")).thenReturn("https://oss/signed");

        assertThat(service.buildPreferredImageUrl(scan)).isEqualTo("https://oss/signed");
    }

    @Test
    @DisplayName("OSS 模式下未迁移记录回退本地")
    void preferredUrl_fallsBackToLocalWhenOssKeyMissing() {
        Scan scan = sampleScan();
        scan.setOssUrl(null);
        when(systemSettingService.getSetting(ImageUrlService.IMAGE_SOURCE_SETTING_KEY)).thenReturn("oss");

        assertThat(service.buildPreferredImageUrl(scan))
                .isEqualTo("http://url-default/25.03/25.03.15/605746-00789508/page.jpg");
        verifyNoInteractions(ossService);
    }

    @Test
    @DisplayName("本地模式 DTO 不生成 OSS 签名")
    void dtoList_localModeDoesNotGenerateOssUrl() {
        BAHDataResponseDTO dto = service.toDtoList(List.of(sampleScan())).getFirst();

        assertThat(dto.getImg_url())
                .isEqualTo("http://url-default/25.03/25.03.15/605746-00789508/page.jpg");
        assertThat(dto.getOssUrl()).isNull();
        verifyNoInteractions(ossService);
    }

    @Test
    @DisplayName("非法图片来源配置回退本地")
    void invalidImageSourceFallsBackToLocal() {
        when(systemSettingService.getSetting(ImageUrlService.IMAGE_SOURCE_SETTING_KEY)).thenReturn("unknown");

        assertThat(service.getEffectiveImageSource()).isEqualTo(ImageUrlService.IMAGE_SOURCE_LOCAL);
    }

    private Scan sampleScan() {
        Scan scan = new Scan();
        scan.setId(1);
        scan.setBah("00789508");
        scan.setBrxh("605746");
        scan.setFolder("25.03.15");
        scan.setFilename("page.jpg");
        scan.setOssUrl("archive/page.jpg");
        return scan;
    }
}
