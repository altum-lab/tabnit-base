package com.altumlab.tabnit.common;

/**
 * 토큰을 만들 수 없다 (규칙에 맞지 않는 이름이나 값, 줄 수 없는 권한, 이미 있는 이름). 아무것도 저장되지 않았다.
 *
 * <p>문구에 토큰의 값을 담지 않는다.
 */
public class ApiTokenRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ApiTokenRejectedException(String message) {
        super(message);
    }
}
