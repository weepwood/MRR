package com.weepwood.imgapi.exception;

import lombok.Getter;

@Getter
public class BusinessException extends RuntimeException {
    private Integer code;
    private String reasonCode;

    public BusinessException(String message) {
        super(message);
        this.code = 400;
    }

    public BusinessException(Integer code, String message) {
        super(message);
        this.code = code;
    }

    public BusinessException(Integer code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public BusinessException(Integer code, String message, String reasonCode) {
        super(message);
        this.code = code;
        this.reasonCode = reasonCode;
    }
}
