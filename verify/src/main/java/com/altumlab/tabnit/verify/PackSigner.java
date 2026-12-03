package com.altumlab.tabnit.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/**
 * 합격 기준의 시험이 Pack 의 사본에 서명한다 (기능 5-4, 카드 B-32). 제품은 서명을 검증만 한다 (D2 AD-472): 서명을 만드는
 * 것은 Pack 을 만든 곳의 일이고, 여기서는 실행기가 그 자리에 선다.
 *
 * <p>열쇠는 실행마다 새로 만들고 실행과 함께 사라진다. 공개 열쇠는 띄우는 제품의 설치 설정으로 넘긴다. 서명의 모양은
 * D6 9절 "서명"이 정한다: 폴더의 모든 파일의 SHA-256 을 적은 목록과, 그 목록에 대한 ECDSA P-256 서명.
 */
final class PackSigner {

    static final String MANIFEST = "MANIFEST.sha256";

    static final String SIGNATURE = "MANIFEST.sig";

    private final KeyPair keys;

    PackSigner() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            this.keys = generator.generateKeyPair();
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("서명할 열쇠를 만들지 못했습니다.", e);
        }
    }

    /** 바이트에 서명한다. DER 를 base64 로 적은 한 줄이다. 변동 피드의 목록에 서명하는 데 쓴다 (카드 C-21). */
    String signature(byte[] bytes) {
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(this.keys.getPrivate());
            signature.update(bytes);
            return Base64.getEncoder().encodeToString(signature.sign());
        }
        catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("서명하지 못했습니다.", e);
        }
    }

    /** 제품의 설치 설정 tabnit.pack-signature.public-keys 에 적는 값. */
    String publicKeySetting() {
        return Base64.getEncoder().encodeToString(this.keys.getPublic().getEncoded());
    }

    /** 폴더의 모든 파일의 목록을 만들고 서명한다. 앞서 있던 서명 파일은 바꾼다. */
    void sign(Path packDir) throws IOException {
        remove(packDir);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(packDir)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        try {
            StringBuilder manifest = new StringBuilder();
            for (Path file : files) {
                manifest.append(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))))
                    .append("  ")
                    .append(packDir.relativize(file).toString().replace('\\', '/'))
                    .append('\n');
            }
            byte[] bytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(this.keys.getPrivate());
            signature.update(bytes);
            Files.write(packDir.resolve(MANIFEST), bytes);
            Files.writeString(packDir.resolve(SIGNATURE), Base64.getMimeEncoder().encodeToString(signature.sign()) + "\n",
                    StandardCharsets.US_ASCII);
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("Pack 의 사본에 서명하지 못했습니다.", e);
        }
    }

    /** 서명 파일을 치운다: 서명이 없는 Pack 으로 돌아간다. */
    static void remove(Path packDir) throws IOException {
        Files.deleteIfExists(packDir.resolve(MANIFEST));
        Files.deleteIfExists(packDir.resolve(SIGNATURE));
    }
}
