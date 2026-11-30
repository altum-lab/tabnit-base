package com.altumlab.tabnit.link;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 변동 피드의 서명을 검증한다 (카드 C-21, D6 7절 "변동 피드", D2 AD-472, AD-490, AD-497).
 *
 * <p>변동 피드는 서명이 붙은 변경 묶음이다. 서명은 <b>목록 한 줄</b>에 대한 것이다 (Pack 의 서명과 같은 방식: ECDSA P-256 과
 * SHA-256, 서명은 DER 를 base64 로 적는다). 목록은 sha256sum 이 내는 모양의 한 줄이다:
 *
 * <pre>파일의 SHA-256 (소문자 16진수 64자), 빈칸 둘, Pack/입력 자료/적용일</pre>
 *
 * <p>서명이 내용뿐 아니라 넣을 곳까지 덮는다: 서명이 맞는 피드를 다른 Pack 이나 다른 입력 자료나 다른 적용일로 다시 넣지
 * 못한다. 제품은 검증만 한다: 서명을 만들지 않는다. 믿는 공개 열쇠는 부르는 쪽이 설치 설정에서 읽어 넘긴다.
 *
 * <p>보는 차례: 믿는 열쇠가 있는가, 서명이 받은 목록의 바이트와 맞는가, 목록의 모양, 목록의 해시가 파일의 것과 같은가, 목록의
 * 넣을 곳이 이 요청의 것과 같은가. 서명이 맞지 않는 목록은 읽지 않는다.
 */
public final class ChangeFeedSignature {

    /** 목록의 크기의 한도 (바이트). 한 줄이다. */
    static final int MAX_MANIFEST_BYTES = 1024;

    private static final Pattern LINE = Pattern.compile("([0-9a-f]{64})  ([^\\r\\n]+)\\n?");

    private ChangeFeedSignature() {
    }

    /**
     * @param trustedKeys 믿는 공개 열쇠. 어느 하나와 맞으면 된다
     * @param manifest 목록의 바이트. 서명은 이 바이트 그대로에 대한 것이다
     * @param signature 서명. DER 를 base64 로 적은 글. 앞뒤의 빈칸과 줄바꿈은 뗀다
     * @param content 피드의 파일의 바이트
     * @throws ChangeFeedRejectedException 받지 않을 때. 무엇이 틀렸는지를 코드로 담는다
     */
    public static void verify(List<PublicKey> trustedKeys, byte[] manifest, String signature, byte[] content, String packId,
            String inputSourceId, LocalDate effectiveDate) {
        Objects.requireNonNull(trustedKeys, "믿는 공개 열쇠의 목록은 반드시 있어야 합니다 (없으면 빈 목록)");
        Objects.requireNonNull(manifest, "목록은 반드시 있어야 합니다");
        Objects.requireNonNull(signature, "서명은 반드시 있어야 합니다");
        Objects.requireNonNull(content, "파일의 내용은 반드시 있어야 합니다");
        Objects.requireNonNull(packId, "Pack 의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(inputSourceId, "입력 자료의 식별자는 반드시 있어야 합니다");
        Objects.requireNonNull(effectiveDate, "적용일은 반드시 있어야 합니다");
        if (trustedKeys.isEmpty()) {
            throw new ChangeFeedRejectedException("NO_TRUSTED_KEY", "이 설치에는 변동 피드의 서명을 검증할 공개 열쇠가 없어 피드를 받지"
                    + " 않습니다. 관리자가 설치 설정 tabnit.feed-signature.public-keys 에 피드를 보내는 쪽의 공개 열쇠를 적어야 합니다.");
        }
        if (!signed(trustedKeys, manifest, signature)) {
            throw new ChangeFeedRejectedException("SIGNATURE_MISMATCH", "변동 피드의 서명이 목록과 맞지 않습니다. 목록이나 서명이"
                    + " 바뀌었거나, 이 설치가 믿지 않는 열쇠로 서명했습니다. 피드를 보낸 쪽에서 목록과 서명을 다시 받으세요.");
        }
        // 서명이 맞는 목록만 읽는다.
        Matcher line = manifest.length > MAX_MANIFEST_BYTES ? null : LINE.matcher(text(manifest));
        if (line == null || !line.matches()) {
            throw new ChangeFeedRejectedException("INVALID_MANIFEST", "변동 피드의 목록의 모양이 틀렸습니다. 한 줄이어야 합니다: 파일의"
                    + " SHA-256 (소문자 16진수 64자), 빈칸 둘, Pack/입력 자료/적용일 (예: 3b…9f  pack-id/input-source/2026-03-01)."
                    + " 피드를 보낸 쪽에서 다시 만들어야 합니다.");
        }
        if (!MessageDigest.isEqual(HexFormat.of().parseHex(line.group(1)), sha256(content))) {
            throw new ChangeFeedRejectedException("CONTENT_MISMATCH", "변동 피드의 파일의 내용이 서명한 목록에 적힌 것과 다릅니다. 파일이"
                    + " 바뀌었습니다. 피드를 보낸 쪽에서 파일과 목록과 서명을 다시 받으세요.");
        }
        // 빗금이 든 식별자는 받지 않는다: 이름을 이어 붙여 다른 곳과 같아 보이게 하지 못한다.
        String target = packId + "/" + inputSourceId + "/" + effectiveDate;
        if (packId.indexOf('/') >= 0 || inputSourceId.indexOf('/') >= 0 || !line.group(2).equals(target)) {
            throw new ChangeFeedRejectedException("TARGET_MISMATCH", "이 변동 피드는 다른 곳에 넣도록 서명한 것입니다. 서명한 목록에 적힌"
                    + " Pack, 입력 자료, 적용일이 이 요청의 것 (" + shown(target) + ")과 같아야 합니다. 넣을 곳과 적용일을 확인하세요.");
        }
    }

    private static boolean signed(List<PublicKey> trustedKeys, byte[] manifest, String signature) {
        byte[] der;
        try {
            der = Base64.getDecoder().decode(signature.strip());
        }
        catch (IllegalArgumentException e) {
            return false;
        }
        for (PublicKey key : trustedKeys) {
            try {
                Signature verifier = Signature.getInstance("SHA256withECDSA");
                verifier.initVerify(key);
                verifier.update(manifest);
                if (verifier.verify(der)) {
                    return true;
                }
            }
            catch (GeneralSecurityException e) {
                // 이 열쇠로는 맞지 않거나 서명의 모양이 틀렸다. 다음 열쇠를 본다: 모두 맞지 않으면 받지 않는다.
            }
        }
        return false;
    }

    /** 목록을 글자로 읽는다. UTF-8 이 아니면 모양이 틀린 것이다 (맞지 않는 글자로 돌려준다). */
    private static String text(byte[] manifest) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(manifest))
                .toString();
        }
        catch (CharacterCodingException e) {
            return "";
        }
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.", e);
        }
    }

    private static String shown(String text) {
        return text.codePointCount(0, text.length()) > 200 ? text.substring(0, text.offsetByCodePoints(0, 200)) + "…" : text;
    }
}
