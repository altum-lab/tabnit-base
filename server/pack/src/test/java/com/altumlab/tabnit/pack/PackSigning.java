package com.altumlab.tabnit.pack;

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
 * 시험이 Pack 폴더에 서명을 만든다. 제품은 서명을 만들지 않는다 (D2 AD-472): 이것은 시험의 도구다.
 *
 * <p>열쇠는 시험을 돌릴 때마다 새로 만든다. 저장소에 열쇠를 두지 않는다.
 */
final class PackSigning {

    private PackSigning() {
    }

    static KeyPair newKeyPair(String curve) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec(curve));
            return generator.generateKeyPair();
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static KeyPair newKeyPair() {
        return newKeyPair("secp256r1");
    }

    /** 설치 설정에 적는 모양 (PEM)의 공개 열쇠. */
    static String pem(KeyPair pair) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    /** 폴더의 모든 파일의 목록을 만들고 서명한다. 앞서 있던 서명 파일은 바꾼다. */
    static void sign(Path packDirectory, KeyPair pair) throws IOException {
        Files.deleteIfExists(packDirectory.resolve("MANIFEST.sha256"));
        Files.deleteIfExists(packDirectory.resolve("MANIFEST.sig"));
        List<Path> files;
        try (Stream<Path> walk = Files.walk(packDirectory)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        StringBuilder manifest = new StringBuilder();
        for (Path file : files) {
            String name = packDirectory.relativize(file).toString().replace('\\', '/');
            manifest.append(sha256(Files.readAllBytes(file))).append("  ").append(name).append('\n');
        }
        writeSigned(packDirectory, manifest.toString(), pair);
    }

    /** 목록의 글을 그대로 적고 그것에 서명한다 (틀린 목록에 맞는 서명을 만들 때 쓴다). */
    static void writeSigned(Path packDirectory, String manifest, KeyPair pair) throws IOException {
        byte[] bytes = manifest.getBytes(StandardCharsets.UTF_8);
        Files.write(packDirectory.resolve("MANIFEST.sha256"), bytes);
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(pair.getPrivate());
            signature.update(bytes);
            Files.writeString(packDirectory.resolve("MANIFEST.sig"),
                    Base64.getMimeEncoder().encodeToString(signature.sign()) + "\n", StandardCharsets.US_ASCII);
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
