package com.altumlab.tabnit.connect;

/**
 * 연결 테스트의 결과 (D7 "소스").
 *
 * @param ok 붙어서 읽을 수 있는가
 * @param code OK, SECRET_MISSING, SECRET_NOT_ALLOWED, SECRET_INVALID, UNREACHABLE, TIMEOUT, AUTH_FAILED, NOT_FOUND, FAILED, INVALID_SOURCE 가운데 하나
 * @param message 사용자에게 보일 문구. 무엇을 하면 되는지까지 적는다. 비밀 값과 밖의 시스템이 준 문구는 담지 않는다
 */
public record ConnectionTestResult(boolean ok, String code, String message) {

    static ConnectionTestResult succeeded(String message) {
        return new ConnectionTestResult(true, "OK", message);
    }

    static ConnectionTestResult failed(String code, String message) {
        return new ConnectionTestResult(false, code, message);
    }
}
