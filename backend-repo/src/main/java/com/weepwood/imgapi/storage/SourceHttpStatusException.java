package com.weepwood.imgapi.storage;

import java.io.IOException;

/** Fixed source and HTTP status only; no URL, credentials or response body. */
public final class SourceHttpStatusException extends IOException {
    private final int statusCode;

    SourceHttpStatusException(String source, int statusCode) {
        super(source + " 图片服务返回状态码 " + statusCode);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}
