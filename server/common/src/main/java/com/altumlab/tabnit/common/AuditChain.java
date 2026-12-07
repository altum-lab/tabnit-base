package com.altumlab.tabnit.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;

/**
 * 감사 기록 한 줄의 해시를 계산한다 (D5 7절, D2 AD-445).
 *
 * <p>해시에 넣는 글은 {@code v1;} 뒤에 차례로 앞 줄의 해시, 일련번호, 언제(1970-01-01 협정 세계시에서 센 마이크로초),
 * 누가, 무엇을, 대상, 기준 날짜(1970-01-01 에서 센 날 수), 결과, HTTP 상태, 그 밖의 내용, 시작의 줄이다. 항목 하나는
 * 값이 없으면 {@code N;}, 있으면 {@code UTF-8 바이트 수:값;} 이다: 값 안에 구분 글자가 있어도 다른 줄과 같은 글이
 * 되지 않는다. 해시는 그 글의 UTF-8 바이트의 SHA-256 을 소문자 16진수로 적은 것이다.
 *
 * <p>스키마 변경 파일 {@code V24__audit_log_hash_chain.sql} 이 옛 줄을 같은 법으로 채운다. 이 법을 바꾸면 이미 적힌
 * 줄이 모두 어긋난다: 바꾸지 않는다.
 *
 * <p><b>열쇠로 서명한 해시</b> (D2 AD-575): 설치에 열쇠가 있으면 새 줄은 {@link #signedHash} 로 만든다. 넣는 글은 같되
 * {@code v2;} 로 시작하고, 해시는 그 글의 HMAC-SHA-256 이다. 열쇠가 없는 사람은 줄을 고친 뒤 이 해시를 다시 만들 수 없다.
 * 줄마다 어느 법인지는 저장소의 {@code hash_version} 이 말한다 ({@link #PLAIN}, {@link #SIGNED}).
 */
final class AuditChain {

    /** 첫 줄이 가리키는 앞 줄의 해시. */
    static final String GENESIS = "0".repeat(64);

    /** 열쇠 없는 SHA-256 으로 만든 줄. */
    static final int PLAIN = 1;

    /** 설치의 열쇠로 만든 HMAC-SHA-256 의 줄. */
    static final int SIGNED = 2;

    private AuditChain() {
    }

    /** 열쇠로 서명한 해시. 넣는 글은 {@link #hash} 와 같되 {@code v2;} 로 시작한다. */
    static String signedHash(byte[] key, String previousHash, long id, Instant occurredAt, String actor, String action,
            String target, LocalDate asOf, String outcome, Integer httpStatus, String detail, Long startedId) {
        String text = text("v2;", previousHash, id, occurredAt, actor, action, target, asOf, outcome, httpStatus, detail,
                startedId);
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new AuditLogException("감사 기록의 서명한 해시(HMAC-SHA-256)를 계산할 수 없습니다. 감사 기록의 열쇠와 자바 실행 환경을"
                    + " 확인하세요.", e);
        }
    }

    static String hash(String previousHash, long id, Instant occurredAt, String actor, String action, String target,
            LocalDate asOf, String outcome, Integer httpStatus, String detail, Long startedId) {
        String text = text("v1;", previousHash, id, occurredAt, actor, action, target, asOf, outcome, httpStatus, detail,
                startedId);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException e) {
            throw new AuditLogException("감사 기록의 해시(SHA-256)를 계산할 수 없습니다. 자바 실행 환경을 확인하세요.", e);
        }
    }

    private static String text(String prefix, String previousHash, long id, Instant occurredAt, String actor, String action,
            String target, LocalDate asOf, String outcome, Integer httpStatus, String detail, Long startedId) {
        StringBuilder text = new StringBuilder(prefix);
        field(text, previousHash);
        field(text, Long.toString(id));
        field(text, Long.toString(micros(occurredAt)));
        field(text, actor);
        field(text, action);
        field(text, target);
        field(text, asOf == null ? null : Long.toString(asOf.toEpochDay()));
        field(text, outcome);
        field(text, httpStatus == null ? null : Integer.toString(httpStatus));
        field(text, detail);
        field(text, startedId == null ? null : Long.toString(startedId));
        return text.toString();
    }

    /** 1970-01-01 협정 세계시에서 센 마이크로초. 저장소가 담는 정밀도다. */
    private static long micros(Instant at) {
        return Math.addExact(Math.multiplyExact(at.getEpochSecond(), 1_000_000L), at.getNano() / 1_000);
    }

    private static void field(StringBuilder text, String value) {
        if (value == null) {
            text.append("N;");
            return;
        }
        text.append(value.getBytes(StandardCharsets.UTF_8).length).append(':').append(value).append(';');
    }
}
