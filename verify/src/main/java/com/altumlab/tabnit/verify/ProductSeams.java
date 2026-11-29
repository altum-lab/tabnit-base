package com.altumlab.tabnit.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 제품에 아직 길이 없는 일을 부르는 자리 (D2 AD-461 의 (2)). 합격 기준의 확인은 입력과 정답을 갖고 있고, 제품을 부르는 곳은
 * 여기 한 군데다. 길이 없는 일은 "제품에 이 길이 없다"로 끝난다.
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
        throw new NoProductPath(seam);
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
}
