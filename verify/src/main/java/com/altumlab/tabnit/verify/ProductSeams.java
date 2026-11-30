package com.altumlab.tabnit.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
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
     * @param context 띄운 제품과 그 Pack 의 사본. 길이 없는 일은 쓰지 않는다
     * @return 제품의 답. 정답 파일의 expect 와 같은 모양이어야 한다
     */
    static Map<String, Object> call(String seam, Map<String, Object> input, AcceptanceChecks.Context context)
            throws IOException {
        if ("load-signed-pack".equals(seam)) {
            return loadSignedPack(input, context);
        }
        if ("read-only-token-write".equals(seam) && context != null && context.admin() != null) {
            return readOnlyTokenWrite(input, context.admin());
        }
        if ("register-entity".equals(seam) && context != null && context.admin() != null) {
            return registerEntity(input, context);
        }
        throw new NoProductPath(seam);
    }

    /**
     * 개체 하나를 등록한다 (카드 C-20, D7 4절 "개체 등록"). 입력의 유형, 키, 값을 그 Pack 에 그대로 보낸다. 적용일은
     * 주지 않는다 (제품이 오늘로 정한다).
     *
     * <p>400 이 제약 때문인지를 가린다: 다른 까닭의 400 (모르는 속성, 틀린 값)이면 견주지 않고 멈춘다. 이 확인이 보려는
     * 것은 "제약을 어겨서 거부한다"이지 "어떤 까닭으로든 거부한다"가 아니다.
     *
     * @return 그 요청의 HTTP 상태 (status)
     */
    private static Map<String, Object> registerEntity(Map<String, Object> input, AcceptanceChecks.Context context) {
        StringBuilder values = new StringBuilder();
        if (input.get("values") instanceof Map<?, ?> given) {
            // 정답 파일에 적힌 차례 그대로 보낸다.
            for (Map.Entry<?, ?> value : given.entrySet()) {
                values.append(values.isEmpty() ? "" : ",")
                    .append(HttpProduct.quoted(String.valueOf(value.getKey())))
                    .append(':')
                    .append(HttpProduct.quoted(String.valueOf(value.getValue())));
            }
        }
        Product.Reply reply = context.admin()
            .postJson("/api/v1/entities",
                    "{\"packId\":" + HttpProduct.quoted(context.packId()) + ",\"entityType\":"
                            + HttpProduct.quoted(String.valueOf(input.get("entityType"))) + ",\"key\":"
                            + HttpProduct.quoted(String.valueOf(input.get("key"))) + ",\"values\":{" + values + "}}");
        if (reply.status() == 400 && !(reply.body() instanceof Map<?, ?> body && "CONSTRAINT_VIOLATION".equals(body.get("code")))) {
            throw new IllegalStateException("등록이 제약이 아닌 까닭으로 거부됐습니다: HTTP 400 " + reply.body());
        }
        return Map.of("status", reply.status());
    }

    /**
     * 서명한 Pack 을 적재한다 (카드 B-32, D6 9절 "서명", D7 10절 "Pack 의 서명").
     *
     * <p>입력의 signature 가 TAMPERED 면: Pack 의 사본에 서명하고, 서명이 맞는 채로 적재되는 것을 먼저 본 뒤 (제품이 이
     * 실행의 열쇠로 서명을 검증한다는 확인), 정의 파일 (pack.ttl)의 한 글자를 고쳐 (서명은 그대로) 다시 적재한다. 끝나면
     * 고친 글자와 서명 파일을 되돌린다: 뒤의 확인은 서명이 없는 Pack 을 쓴다.
     *
     * @return loaded (적재됐는가), packVersion (그 뒤에 적재되어 있는 Pack 의 버전)
     */
    private static Map<String, Object> loadSignedPack(Map<String, Object> input, AcceptanceChecks.Context context)
            throws IOException {
        if (!"TAMPERED".equals(input.get("signature"))) {
            throw new IllegalStateException("load-signed-pack 이 모르는 입력입니다: " + input);
        }
        if (context == null || context.signer() == null) {
            throw new IllegalStateException("이 실행에는 서명할 열쇠가 없습니다.");
        }
        Path definition = context.packDir().resolve("pack.ttl");
        String before = Files.readString(definition, StandardCharsets.UTF_8);
        try {
            context.signer().sign(context.packDir());
            Product.Reply signed = context.admin().loadPack(context.packId());
            if (signed.status() != 200) {
                throw new IllegalStateException("서명이 맞는 Pack 을 적재하지 못했습니다: HTTP " + signed.status() + " " + signed.body());
            }
            // 한 글자를 고친다: 맨 끝의 줄바꿈을 빈칸으로 (줄바꿈으로 끝나지 않으면 빈칸 하나를 덧붙인다). 어느 Pack 에나
            // 된다. 정의의 뜻은 그대로라, 서명을 보지 않는 제품이면 받는다.
            String kept = before.endsWith("\n") ? before.substring(0, before.length() - 1) : before;
            Files.writeString(definition, kept + " ", StandardCharsets.UTF_8);
            Product.Reply tampered = context.admin().loadPack(context.packId());
            boolean rejectedAsInvalid = tampered.status() == 422
                    && "PACK_INVALID".equals(AcceptanceChecks.field(tampered.body(), "code"));
            if (tampered.status() != 200 && !rejectedAsInvalid) {
                throw new IllegalStateException("훼손된 Pack 의 적재가 뜻밖의 답으로 끝났습니다: HTTP " + tampered.status() + " "
                        + tampered.body());
            }
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("loaded", tampered.status() == 200);
            answer.put("packVersion", AcceptanceChecks.packVersion(context));
            return answer;
        }
        finally {
            // 되돌리기가 실패해도 서명 파일은 치운다: 남으면 뒤의 확인이 모두 서명 때문에 거부된다.
            try {
                Files.writeString(definition, before, StandardCharsets.UTF_8);
            }
            finally {
                PackSigner.remove(context.packDir());
            }
        }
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
