package com.weepwood.imgapi.service;

import org.springframework.http.MediaType;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

public interface ImageContentService {

    ImageContent open(Integer scanId);

    /** Authorization and storage opening must use the same current scan metadata. */
    ScopedImage openExternal(Integer scanId, com.weepwood.imgapi.security.ExternalArchiveGrant grant);

    record ScopedImage(ImageContent content, String bah, String sjh) {}

    ImageContent openLegacy(String bah, String brxh, String folder, String filename);

    /**
     * @param auditTarget 访问审计目标（病案号，或“病案号:上架号”），与档案袋列表审计口径一致；
     *                    审计落库前由 AuditPayloadSanitizer 做 HMAC 保护，不以明文保存
     */
    record ImageContent(
            InputStream inputStream,
            String filename,
            MediaType mediaType,
            Long contentLength,
            String auditTarget,
            Duration transferBudget
    ) implements AutoCloseable {

        public ImageContent(InputStream inputStream, String filename, MediaType mediaType, Long contentLength) {
            this(inputStream, filename, mediaType, contentLength, null);
        }

        public ImageContent(InputStream inputStream, String filename, MediaType mediaType, Long contentLength,
                            String auditTarget) {
            this(inputStream, filename, mediaType, contentLength, auditTarget, Duration.ofSeconds(120));
        }

        @Override
        public void close() throws IOException {
            inputStream.close();
        }
    }
}
