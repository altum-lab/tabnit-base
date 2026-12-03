package com.altumlab.tabnit.link;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * C-21 가운데 link 의 일: 변동 피드의 서명을 검증한다 (D6 7절 "변동 피드", D2 AD-472, AD-490, AD-497).
 *
 * <p>서명은 목록 한 줄에 대한 것이다: 파일의 SHA-256 과, 넣을 곳 (Pack/입력 자료/적용일). 서명이 목록과 맞는지, 목록이
 * 파일과 넣을 곳과 같은지를 본다. 저장소를 쓰지 않는다. 열쇠는 시험이 만든다.
 */
class ChangeFeedSignatureTest {

    private static final KeyPair KEYS = keys();

    private static final KeyPair OTHER = keys();

    private static final LocalDate DAY = LocalDate.parse("2026-03-01");

    private static final byte[] CONTENT = "code,title\nB-1,첫째\n".getBytes(StandardCharsets.UTF_8);

    @Test
    void 서명이_목록과_맞고_목록이_파일과_넣을_곳과_같으면_받는다() {
        byte[] manifest = manifest(CONTENT, "feed-pack/src/2026-03-01");

        assertThatCode(() -> verify(List.of(KEYS.getPublic()), manifest, sign(KEYS, manifest), CONTENT, "feed-pack", "src", DAY))
            .doesNotThrowAnyException();
        // 믿는 열쇠가 여럿이면 어느 하나와 맞으면 된다.
        assertThatCode(() -> verify(List.of(OTHER.getPublic(), KEYS.getPublic()), manifest, sign(KEYS, manifest), CONTENT,
                "feed-pack", "src", DAY))
            .doesNotThrowAnyException();
        // 서명의 base64 는 줄을 나눠 적어도 된다 (openssl 과 base64 는 줄을 나눈다).
        String wrapped = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(Base64.getDecoder().decode(sign(KEYS, manifest))) + "\n";
        org.assertj.core.api.Assertions.assertThat(wrapped.strip()).contains("\n");
        assertThatCode(() -> verify(List.of(KEYS.getPublic()), manifest, wrapped, CONTENT, "feed-pack", "src", DAY))
            .doesNotThrowAnyException();
        // 윈도우에서 만든 목록: 줄의 끝이 CRLF 다. 서명은 그 바이트 그대로에 대한 것이다.
        byte[] crlf = new String(manifest, StandardCharsets.UTF_8).replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
        assertThatCode(() -> verify(List.of(KEYS.getPublic()), crlf, sign(KEYS, crlf), CONTENT, "feed-pack", "src", DAY))
            .doesNotThrowAnyException();
        // 목록의 끝의 줄바꿈은 없어도 된다 (서명은 받은 바이트 그대로에 대한 것이다). 서명의 앞뒤의 빈칸과 줄바꿈은 뗀다.
        byte[] bare = new String(manifest, StandardCharsets.UTF_8).strip().getBytes(StandardCharsets.UTF_8);
        assertThatCode(() -> verify(List.of(KEYS.getPublic()), bare, "  " + sign(KEYS, bare) + "\n", CONTENT, "feed-pack", "src", DAY))
            .doesNotThrowAnyException();
    }

    @Test
    void 믿는_열쇠가_없으면_받지_않는다() {
        byte[] manifest = manifest(CONTENT, "feed-pack/src/2026-03-01");

        assertRejected(() -> verify(List.of(), manifest, sign(KEYS, manifest), CONTENT, "feed-pack", "src", DAY), "NO_TRUSTED_KEY");
    }

    @Test
    void 서명이_목록과_맞지_않으면_받지_않는다() {
        byte[] manifest = manifest(CONTENT, "feed-pack/src/2026-03-01");
        String signature = sign(KEYS, manifest);

        // 다른 열쇠의 서명, 목록을 고친 것, 서명을 고친 것, 서명이 아닌 글자, 빈 서명.
        assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, sign(OTHER, manifest), CONTENT, "feed-pack", "src", DAY),
                "SIGNATURE_MISMATCH");
        byte[] edited = manifest(CONTENT, "feed-pack/src/2026-03-02");
        assertRejected(() -> verify(List.of(KEYS.getPublic()), edited, signature, CONTENT, "feed-pack", "src",
                LocalDate.parse("2026-03-02")), "SIGNATURE_MISMATCH");
        for (String broken : new String[] { signature.substring(0, signature.length() - 8) + "AAAAAAA=", "서명이 아니다", "", "AAAA",
                Base64.getEncoder().encodeToString(new byte[200]), "A".repeat(5000) }) {
            assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, broken, CONTENT, "feed-pack", "src", DAY),
                    "SIGNATURE_MISMATCH");
        }
    }

    @Test
    void 파일의_내용이_한_글자라도_다르면_받지_않는다() {
        byte[] manifest = manifest(CONTENT, "feed-pack/src/2026-03-01");
        byte[] tampered = "code,title\nB-1,첫쨰\n".getBytes(StandardCharsets.UTF_8);

        assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, sign(KEYS, manifest), tampered, "feed-pack", "src", DAY),
                "CONTENT_MISMATCH");
        assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, sign(KEYS, manifest), new byte[0], "feed-pack", "src", DAY),
                "CONTENT_MISMATCH");
    }

    @Test
    void 서명한_곳이_아닌_Pack_이나_입력_자료나_적용일로는_넣지_못한다() {
        byte[] manifest = manifest(CONTENT, "feed-pack/src/2026-03-01");
        String signature = sign(KEYS, manifest);

        assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, signature, CONTENT, "other-pack", "src", DAY),
                "TARGET_MISMATCH");
        assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, signature, CONTENT, "feed-pack", "other", DAY),
                "TARGET_MISMATCH");
        assertRejected(() -> verify(List.of(KEYS.getPublic()), manifest, signature, CONTENT, "feed-pack", "src", DAY.plusDays(1)),
                "TARGET_MISMATCH");
        // 이름을 이어 붙여 다른 곳과 같아 보이게 할 수 없다: 빗금이 든 식별자는 받지 않는다.
        byte[] joined = manifest(CONTENT, "a/b/c/2026-03-01");
        assertRejected(() -> verify(List.of(KEYS.getPublic()), joined, sign(KEYS, joined), CONTENT, "a/b", "c", DAY), "TARGET_MISMATCH");
        assertRejected(() -> verify(List.of(KEYS.getPublic()), joined, sign(KEYS, joined), CONTENT, "a", "b/c", DAY), "TARGET_MISMATCH");
    }

    @Test
    void 목록의_모양이_틀리면_서명이_맞아도_받지_않는다() {
        String hash = HexFormat.of().formatHex(sha256(CONTENT));
        String target = "feed-pack/src/2026-03-01";
        // 줄이 둘, 빈칸이 하나, 대문자의 해시, 짧은 해시, 이름이 없는 것, 글자가 아닌 바이트, 빈 목록, 아주 긴 목록, 줄바꿈이 둘.
        for (byte[] bad : new byte[][] { (hash + "  " + target + "\n" + hash + "  " + target + "\n").getBytes(StandardCharsets.UTF_8),
                (hash + " " + target + "\n").getBytes(StandardCharsets.UTF_8),
                (hash.toUpperCase() + "  " + target + "\n").getBytes(StandardCharsets.UTF_8),
                (hash.substring(1) + "  " + target + "\n").getBytes(StandardCharsets.UTF_8),
                (hash + "  \n").getBytes(StandardCharsets.UTF_8), new byte[] { (byte) 0xff, (byte) 0xfe, 0x20, 0x20, 0x61 },
                new byte[0], (hash + "  " + "x".repeat(5000) + "\n").getBytes(StandardCharsets.UTF_8),
                (hash + "  " + target + "\n\n").getBytes(StandardCharsets.UTF_8),
                (hash + "  " + target + "\r").getBytes(StandardCharsets.UTF_8) }) {
            assertRejected(() -> verify(List.of(KEYS.getPublic()), bad, sign(KEYS, bad), CONTENT, "feed-pack", "src", DAY),
                    "INVALID_MANIFEST");
        }
    }

    // ── 도우미 ──────────────────────────────────────────────────

    private static void verify(List<PublicKey> keys, byte[] manifest, String signature, byte[] content, String packId,
            String inputSourceId, LocalDate effectiveDate) {
        ChangeFeedSignature.verify(keys, manifest, signature, content, packId, inputSourceId, effectiveDate);
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ChangeFeedRejectedException.class, e -> {
            org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo(code);
            org.assertj.core.api.Assertions.assertThat(e.getMessage()).isNotBlank();
        });
    }

    /** sha256sum 이 내는 모양의 한 줄. */
    private static byte[] manifest(byte[] content, String target) {
        return (HexFormat.of().formatHex(sha256(content)) + "  " + target + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        }
        catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sign(KeyPair keys, byte[] manifest) {
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(keys.getPrivate());
            signature.update(manifest);
            return Base64.getEncoder().encodeToString(signature.sign());
        }
        catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair keys() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        }
        catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
