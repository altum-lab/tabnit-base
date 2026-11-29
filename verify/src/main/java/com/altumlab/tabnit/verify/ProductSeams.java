package com.altumlab.tabnit.verify;

import java.util.Map;

/**
 * 제품에 아직 길이 없는 일을 부르는 자리 (D2 AD-461 의 (2)). 합격 기준의 확인은 입력과 정답을 갖고 있고, 제품을 부르는 곳은
 * 여기 한 군데다. 길이 생긴 일은 그 길로 부르고, 나머지는 "제품에 이 길이 없다"로 끝난다.
 *
 * <p>그 기능을 만드는 카드가 여기에 그 길을 채운다: API 의 이름과 모양은 그 카드가 D7 에 정한다. 이 클래스는 정하지 않는다.
 */
final class ProductSeams {

    /** 제품에 그 일을 시킬 길이 없다. */
    static final class NoProductPath extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NoProductPath(String seam) {
            super("제품에 이 길이 없습니다: " + seam);
        }
    }

    private ProductSeams() {
    }

    /**
     * @param seam 일의 이름 (정답 파일의 seam)
     * @param input 그 일의 입력 (정답 파일의 input)
     * @return 제품의 답. 정답 파일의 expect 와 같은 모양이어야 한다
     */
    static Map<String, Object> call(String seam, Map<String, Object> input, HttpProduct product) {
        if ("read-only-token-write".equals(seam) && product != null) {
            return readOnlyTokenWrite(input, product);
        }
        throw new NoProductPath(seam);
    }

    /** 보기만 가진 토큰이 통하는지 보는 호출: 보기 권한이 지키는 조회 하나 (Pack 의 목록). */
    private static final String READ_PROBE = "/api/v1/packs";

    private static void revoke(HttpProduct admin, String name) {
        Product.Reply revoked = admin.postJson("/api/v1/api-token-revocations", "{\"name\":" + HttpProduct.quoted(name) + "}");
        if (revoked.status() != 200) {
            throw new IllegalStateException("확인에 쓴 토큰 " + name + " 을(를) 폐기하지 못했습니다: HTTP " + revoked.status() + " " + revoked.body());
        }
    }

    /** 이름이 이미 있을 때 번호를 올려 다시 만들어 보는 횟수. 같은 제품에 여러 번 돌려도 돈다. */
    private static final int MAX_TOKEN_NAMES = 50;

    /**
     * 보기만 가진 토큰을 만들어, 그 토큰으로 입력이 적은 요청을 부른다 (카드 E-30, D7 9절 "밖의 시스템이 쓰는 토큰").
     *
     * @param input method 와 path. 바꾸는 요청은 빈 본문으로 보낸다
     * @param admin 토큰을 만들 수 있는 사람의 로그인
     * @return 그 요청의 HTTP 상태 (status)
     */
    private static Map<String, Object> readOnlyTokenWrite(Map<String, Object> input, HttpProduct admin) {
        String token = null;
        String name = null;
        for (int number = 1; number <= MAX_TOKEN_NAMES && token == null; number++) {
            name = "acceptance-read-only-" + number;
            Product.Reply issued = admin.postJson("/api/v1/api-tokens",
                    "{\"name\":" + HttpProduct.quoted(name) + ",\"permissions\":[\"READ\"]}");
            if (issued.status() == 200 && issued.body() instanceof Map<?, ?> body && body.get("token") instanceof String value) {
                token = value;
            }
            else if (issued.status() != 409) {
                throw new IllegalStateException("보기만 가진 토큰을 만들지 못했습니다: HTTP " + issued.status() + " " + issued.body());
            }
        }
        if (token == null) {
            throw new IllegalStateException("보기만 가진 토큰을 만들지 못했습니다: 쓸 이름이 남지 않았습니다 (acceptance-read-only-1 ~ "
                    + MAX_TOKEN_NAMES + ")");
        }
        String method = String.valueOf(input.get("method"));
        Product.Reply reply;
        try {
            // 토큰이 통하는지 먼저 본다: 보는 호출이 되어야 한다. 토큰이 아예 통하지 않아 모든 호출이 거부되는 제품이
            // 이 확인을 통과하지 않게 한다.
            Product.Reply read = admin.withToken(token, "GET", READ_PROBE, null);
            if (read.status() != 200) {
                throw new IllegalStateException("보기만 가진 토큰으로 보는 호출 (GET " + READ_PROBE + ")이 되지 않습니다: HTTP "
                        + read.status() + " " + read.body());
            }
            reply = admin.withToken(token, method, String.valueOf(input.get("path")), "GET".equals(method) ? null : "{}");
        }
        catch (RuntimeException e) {
            // 쓰고 난 토큰을 제품에 쓸 수 있는 채로 남겨 두지 않는다. 부르다 멈췄어도 폐기한다. 폐기하지 못한 것이
            // 멈춘 까닭을 가리지 않게 한다: 처음의 까닭을 그대로 던지고 폐기의 실패는 거기에 붙인다.
            try {
                revoke(admin, name);
            }
            catch (RuntimeException revokeFailure) {
                e.addSuppressed(revokeFailure);
            }
            throw e;
        }
        revoke(admin, name);
        return Map.of("status", reply.status());
    }
}
