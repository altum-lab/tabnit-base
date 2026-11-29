package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-32 수용 기준: 서명이 훼손된 Pack 은 거부하고 적재된 Pack 은 그대로다. 제품은 서명을 검증만 한다. 서명이 없는 Pack 을
 * 받을지는 설치 설정으로 정한다 (D6 9절 "서명", D2 AD-472, AD-490).
 *
 * <p>지어낸 이름의 작은 Pack 으로 본다. 열쇠는 시험을 돌릴 때마다 새로 만든다.
 */
class PackSignatureTest {

    private static final Instant LOADED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final String PREFIXES = """
            @prefix rdfs:   <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix owl:    <http://www.w3.org/2002/07/owl#> .
            @prefix tabnit: <urn:tabnit:vocab:> .
            """;

    private static final KeyPair KEYS = PackSigning.newKeyPair();

    private static final PackSignaturePolicy TRUSTING = PackSignaturePolicy.of(PackSigning.pem(KEYS), false);

    @TempDir
    Path temp;

    // ── 서명이 맞는 Pack ────────────────────────────────────────────

    @Test
    void 서명이_맞는_Pack은_문제가_없다() throws IOException {
        Path dir = pack("sig-ok");
        PackSigning.sign(dir, KEYS);

        assertThat(PackSignature.check(dir, TRUSTING)).isEmpty();
        assertThat(PackSignature.check(dir, PackSignaturePolicy.of(PackSigning.pem(KEYS), true))).isEmpty();
    }

    @Test
    void 목록은_sha256sum이_내는_여러_모양을_받는다() throws IOException {
        Path dir = pack("sig-forms");
        StringBuilder manifest = new StringBuilder();
        // 차례가 섞여 있고, 앞에 ./ 가 붙고, 이진 방식의 표시(*)가 있고, 줄 끝이 CRLF 다.
        manifest.append(hash(dir, "pack.ttl")).append("  ./pack.ttl\r\n");
        manifest.append(hash(dir, "data/행.csv")).append(" *data/행.csv\n");
        manifest.append(hash(dir, "ontology.ttl")).append("  ontology.ttl\n");
        manifest.append(hash(dir, "constraints.ttl")).append("  constraints.ttl\n\n");
        PackSigning.writeSigned(dir, manifest.toString(), KEYS);

        assertThat(PackSignature.check(dir, TRUSTING)).isEmpty();
    }

    @Test
    void 믿는_열쇠가_여럿이면_어느_하나와_맞으면_된다() throws IOException {
        Path dir = pack("sig-two-keys");
        PackSigning.sign(dir, KEYS);
        String both = PackSigning.pem(PackSigning.newKeyPair()) + PackSigning.pem(KEYS);

        assertThat(PackSignature.check(dir, PackSignaturePolicy.of(both, true))).isEmpty();
    }

    // ── 서명이 없는 Pack ────────────────────────────────────────────

    @Test
    void 서명이_없는_Pack은_요구하지_않는_설치에서는_받고_요구하는_설치에서는_거부한다() throws IOException {
        Path dir = pack("sig-none");

        assertThat(PackSignature.check(dir, PackSignaturePolicy.none())).isEmpty();
        assertThat(PackSignature.check(dir, TRUSTING)).isEmpty();
        assertThat(reason(dir, PackSignaturePolicy.of(PackSigning.pem(KEYS), true)))
            .isEqualTo(PackSignatureRejectedException.Reason.UNSIGNED);
    }

    @Test
    void 서명_파일이_하나만_있으면_거부한다() throws IOException {
        Path onlyList = pack("sig-only-list");
        PackSigning.sign(onlyList, KEYS);
        Files.delete(onlyList.resolve("MANIFEST.sig"));
        Path onlySignature = pack("sig-only-sig");
        PackSigning.sign(onlySignature, KEYS);
        Files.delete(onlySignature.resolve("MANIFEST.sha256"));

        assertThat(reason(onlyList, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.INCOMPLETE);
        assertThat(reason(onlySignature, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.INCOMPLETE);
        assertThat(reason(onlyList, PackSignaturePolicy.none())).isEqualTo(PackSignatureRejectedException.Reason.INCOMPLETE);
    }

    @Test
    void 서명한_Pack을_공개_열쇠가_없는_설치는_받지_않는다() throws IOException {
        Path dir = pack("sig-no-key");
        PackSigning.sign(dir, KEYS);

        assertThat(reason(dir, PackSignaturePolicy.none())).isEqualTo(PackSignatureRejectedException.Reason.NO_TRUSTED_KEY);
    }

    // ── 훼손된 Pack ────────────────────────────────────────────────

    @Test
    void 서명한_뒤에_파일의_한_글자를_고치면_그_파일을_알리며_거부한다() throws IOException {
        Path dir = pack("sig-edited");
        PackSigning.sign(dir, KEYS);
        Path file = dir.resolve("pack.ttl");
        Files.writeString(file, Files.readString(file).replace("이름표", "이름포"), StandardCharsets.UTF_8);

        List<PackProblem> problems = PackSignature.check(dir, TRUSTING);

        assertThat(problems).singleElement().satisfies(problem -> {
            assertThat(problem.file()).isEqualTo("pack.ttl");
            assertThat(problem.message()).contains("서명");
        });
        assertThat(reason(dir, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.CONTENT_MISMATCH);
    }

    @Test
    void 정의가_아닌_파일을_고쳐도_거부한다() throws IOException {
        Path dir = pack("sig-data-edited");
        PackSigning.sign(dir, KEYS);
        Files.writeString(dir.resolve("data/행.csv"), "a,b\n1,3\n", StandardCharsets.UTF_8);

        assertThat(PackSignature.check(dir, TRUSTING)).extracting(PackProblem::file).containsExactly("data/행.csv");
    }

    @Test
    void 서명한_뒤에_더하거나_뺀_파일을_모두_이름의_순서로_알린다() throws IOException {
        Path dir = pack("sig-added-removed");
        PackSigning.sign(dir, KEYS);
        Files.writeString(dir.resolve("rules.ttl"), "", StandardCharsets.UTF_8);
        Files.createDirectories(dir.resolve("mappings"));
        Files.writeString(dir.resolve("mappings/extra.ttl"), "", StandardCharsets.UTF_8);
        Files.delete(dir.resolve("data/행.csv"));

        List<PackProblem> problems = PackSignature.check(dir, TRUSTING);

        assertThat(problems).extracting(PackProblem::file).containsExactly("data/행.csv", "mappings/extra.ttl", "rules.ttl");
        assertThat(problems.get(0).message()).contains("없습니다");
        assertThat(problems.get(1).message()).contains("목록에 없는");
    }

    @Test
    void 대문자와_소문자만_다른_이름의_서명_파일이_맨_위에_있으면_거부한다() throws IOException {
        Path dir = pack("sig-lower-name");
        // 아래 폴더의 것은 보통 파일이다: 목록에 있으면 받는다.
        Files.writeString(dir.resolve("data/manifest.sig"), "보통 파일", StandardCharsets.UTF_8);
        PackSigning.sign(dir, KEYS);
        assertThat(PackSignature.check(dir, TRUSTING)).isEmpty();

        Files.deleteIfExists(dir.resolve("MANIFEST.sha256"));
        Files.deleteIfExists(dir.resolve("MANIFEST.sig"));
        Files.writeString(dir.resolve("manifest.sig"), "보통 파일", StandardCharsets.UTF_8);
        // 대문자와 소문자를 가리지 않는 파일 시스템에서는 이것이 서명 파일 자신이다. 둘을 둘 수 없다: 건너뛴다.
        org.junit.jupiter.api.Assumptions.assumeFalse(Files.exists(dir.resolve("MANIFEST.sig")));
        PackSigning.sign(dir, KEYS);

        assertThat(PackSignature.check(dir, TRUSTING)).singleElement().satisfies(problem -> {
            assertThat(problem.file()).isEqualTo("manifest.sig");
            assertThat(problem.message()).contains("대문자와 소문자");
        });
    }

    @Test
    void 지운_파일의_이름으로_만든_폴더_아래의_파일도_알린다() throws IOException {
        Path dir = pack("sig-file-to-folder");
        Files.writeString(dir.resolve("extra"), "파일", StandardCharsets.UTF_8);
        PackSigning.sign(dir, KEYS);
        Files.delete(dir.resolve("extra"));
        Files.createDirectories(dir.resolve("extra"));
        Files.writeString(dir.resolve("extra/added.ttl"), "더한 것", StandardCharsets.UTF_8);

        assertThat(PackSignature.check(dir, TRUSTING)).extracting(PackProblem::file).containsExactly("extra", "extra/added.ttl");
    }

    @Test
    void 소문자로만_적은_서명_파일_둘은_어느_파일_시스템에서나_서명이_없는_Pack이다() throws IOException {
        Path dir = pack("sig-lowercase-pair");
        PackSigning.sign(dir, KEYS);
        Files.move(dir.resolve("MANIFEST.sha256"), dir.resolve("manifest.sha256.tmp"));
        Files.move(dir.resolve("manifest.sha256.tmp"), dir.resolve("manifest.sha256"));
        Files.move(dir.resolve("MANIFEST.sig"), dir.resolve("manifest.sig.tmp"));
        Files.move(dir.resolve("manifest.sig.tmp"), dir.resolve("manifest.sig"));

        assertThat(PackSignature.check(dir, TRUSTING)).isEmpty();
        assertThat(PackSignature.require(dir, TRUSTING)).isFalse();
        assertThat(reason(dir, PackSignaturePolicy.of(PackSigning.pem(KEYS), true)))
            .isEqualTo(PackSignatureRejectedException.Reason.UNSIGNED);
    }

    @Test
    void 목록을_고치면_서명이_맞지_않아_거부한다() throws IOException {
        Path dir = pack("sig-list-edited");
        PackSigning.sign(dir, KEYS);
        // 파일을 고치고 목록의 해시도 맞춰 고쳤다. 서명은 그대로다.
        Path file = dir.resolve("ontology.ttl");
        String before = hash(dir, "ontology.ttl");
        Files.writeString(file, Files.readString(file) + "\n", StandardCharsets.UTF_8);
        Path list = dir.resolve("MANIFEST.sha256");
        Files.writeString(list, Files.readString(list).replace(before, hash(dir, "ontology.ttl")), StandardCharsets.UTF_8);

        assertThat(PackSignature.check(dir, TRUSTING)).singleElement()
            .satisfies(problem -> assertThat(problem.file()).isEqualTo("MANIFEST.sig"));
        assertThat(reason(dir, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.SIGNATURE_MISMATCH);
    }

    @Test
    void 다른_열쇠로_한_서명과_서명이_아닌_글은_거부한다() throws IOException {
        Path other = pack("sig-other-key");
        PackSigning.sign(other, PackSigning.newKeyPair());
        Path garbage = pack("sig-garbage");
        PackSigning.sign(garbage, KEYS);
        Files.writeString(garbage.resolve("MANIFEST.sig"), "서명이 아닌 글", StandardCharsets.UTF_8);
        Path notDer = pack("sig-not-der");
        PackSigning.sign(notDer, KEYS);
        Files.writeString(notDer.resolve("MANIFEST.sig"), Base64.getEncoder().encodeToString(new byte[] { 1, 2, 3 }));
        Path empty = pack("sig-empty");
        PackSigning.sign(empty, KEYS);
        Files.writeString(empty.resolve("MANIFEST.sig"), "");

        for (Path dir : List.of(other, garbage, notDer, empty)) {
            assertThat(reason(dir, TRUSTING)).as(dir.getFileName().toString())
                .isEqualTo(PackSignatureRejectedException.Reason.SIGNATURE_MISMATCH);
        }
    }

    // ── 틀린 목록 (서명은 맞다) ─────────────────────────────────────────

    @Test
    void 목록의_줄이_틀리면_줄의_번호를_알리며_거부한다() throws IOException {
        String good = "0".repeat(64);
        for (String line : List.of("해시가 아니다  pack.ttl", good + " pack.ttl", good.toUpperCase().replace('0', 'A') + "  pack.ttl",
                good + "  ../pack.ttl", good + "  /etc/pack.ttl", good + "  a//b", good + "  a/./b", good + "  a\\b",
                good + "  MANIFEST.sig", good + "  ", "\\" + good + "  pack.ttl")) {
            Path dir = pack("sig-bad-line");
            PackSigning.writeSigned(dir, hash(dir, "pack.ttl") + "  pack.ttl\n" + line + "\n", KEYS);

            List<PackProblem> problems = PackSignature.check(dir, TRUSTING);

            assertThat(problems).as(line).isNotEmpty();
            assertThat(problems.get(0).file()).as(line).isEqualTo("MANIFEST.sha256");
            assertThat(problems.get(0).item()).as(line).isEqualTo("2행");
            assertThat(reason(dir, TRUSTING)).as(line).isEqualTo(PackSignatureRejectedException.Reason.MANIFEST_INVALID);
        }
    }

    @Test
    void 같은_파일을_두_번_적은_목록과_UTF8이_아닌_목록은_거부한다() throws IOException {
        Path twice = pack("sig-twice");
        String line = hash(twice, "pack.ttl") + "  pack.ttl\n";
        PackSigning.writeSigned(twice, line + line, KEYS);
        Path latin = pack("sig-latin");
        PackSigning.sign(latin, KEYS);
        Files.write(latin.resolve("MANIFEST.sha256"), new byte[] { (byte) 0xff, (byte) 0xfe, 'a' });

        assertThat(reason(twice, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.MANIFEST_INVALID);
        // 목록의 글을 읽기 전에 서명을 본다: 고친 목록은 서명이 맞지 않는다.
        assertThat(reason(latin, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.SIGNATURE_MISMATCH);
    }

    @Test
    void 폴더_안의_바로가기는_따라가지_않고_거부한다() throws IOException {
        Path dir = pack("sig-link");
        Path outside = Files.writeString(temp.resolve("outside.txt"), "밖의 파일", StandardCharsets.UTF_8);
        Files.createSymbolicLink(dir.resolve("data/link.csv"), outside);
        PackSigning.writeSigned(dir, hash(dir, "pack.ttl") + "  pack.ttl\n" + hash(dir, "ontology.ttl") + "  ontology.ttl\n"
                + hash(dir, "constraints.ttl") + "  constraints.ttl\n" + hash(dir, "data/행.csv") + "  data/행.csv\n"
                + PackSigning.sha256(Files.readAllBytes(outside)) + "  data/link.csv\n", KEYS);

        assertThat(PackSignature.check(dir, TRUSTING)).extracting(PackProblem::file).contains("data/link.csv");
        assertThat(reason(dir, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.CONTENT_MISMATCH);
    }

    @Test
    void 같은_Pack을_두_번_보면_문제의_목록이_같다() throws IOException {
        Path dir = pack("sig-twice-run");
        PackSigning.sign(dir, KEYS);
        for (String name : List.of("z.ttl", "b.ttl", "a/y.ttl", "a/c.ttl", "가.ttl")) {
            Files.createDirectories(dir.resolve(name).getParent());
            Files.writeString(dir.resolve(name), name, StandardCharsets.UTF_8);
        }

        List<PackProblem> first = PackSignature.check(dir, TRUSTING);

        assertThat(first).extracting(PackProblem::file).containsExactly("a/c.ttl", "a/y.ttl", "b.ttl", "z.ttl", "가.ttl");
        assertThat(PackSignature.check(dir, TRUSTING)).isEqualTo(first);
    }

    @Test
    void 목록의_틀린_줄이_열을_넘어도_줄의_차례대로_알린다() throws IOException {
        Path dir = pack("sig-many-bad-lines");
        StringBuilder manifest = new StringBuilder(hash(dir, "pack.ttl") + "  pack.ttl\n");
        for (int i = 0; i < 11; i++) {
            manifest.append("틀린 줄\n");
        }
        PackSigning.writeSigned(dir, manifest.toString(), KEYS);

        assertThat(PackSignature.check(dir, TRUSTING)).extracting(PackProblem::item)
            .containsExactly("2행", "3행", "4행", "5행", "6행", "7행", "8행", "9행", "10행", "11행", "12행");
    }

    @Test
    void 읽을_권한이_없는_파일은_서버의_오류가_아니라_그_파일을_알리며_거부한다() throws IOException {
        Path dir = pack("sig-unreadable");
        PackSigning.sign(dir, KEYS);
        Path file = dir.resolve("data/행.csv");
        org.junit.jupiter.api.Assumptions.assumeTrue(file.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Files.setPosixFilePermissions(file, java.util.Set.of());
        try {
            // 관리자 권한으로 도는 환경에서는 권한이 없어도 읽힌다: 건너뛴다.
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(file));

            assertThat(PackSignature.check(dir, TRUSTING)).singleElement().satisfies(problem -> {
                assertThat(problem.file()).isEqualTo("data/행.csv");
                assertThat(problem.message()).contains("읽지 못해").contains("읽을 권한이 없습니다");
            });
            assertThat(reason(dir, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.CONTENT_MISMATCH);
        }
        finally {
            Files.setPosixFilePermissions(file, java.util.Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
        }
    }

    @Test
    void 읽을_권한이_없는_폴더는_그_폴더_하나만_알리고_읽지_못한_서명_파일은_그_파일을_알린다() throws IOException {
        Path dir = pack("sig-unreadable-dir");
        PackSigning.sign(dir, KEYS);
        Path data = dir.resolve("data");
        Path list = dir.resolve("MANIFEST.sha256");
        org.junit.jupiter.api.Assumptions.assumeTrue(data.getFileSystem().supportedFileAttributeViews().contains("posix"));
        java.util.Set<java.nio.file.attribute.PosixFilePermission> all = java.nio.file.attribute.PosixFilePermissions
            .fromString("rwx------");
        try {
            Files.setPosixFilePermissions(data, java.util.Set.of());
            // 관리자 권한으로 도는 환경에서는 권한이 없어도 읽힌다: 건너뛴다.
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(data));

            assertThat(PackSignature.check(dir, TRUSTING)).extracting(PackProblem::file).containsExactly("data");

            Files.setPosixFilePermissions(data, all);
            Files.setPosixFilePermissions(list, java.util.Set.of());
            assertThat(PackSignature.check(dir, TRUSTING)).extracting(PackProblem::file).containsExactly("MANIFEST.sha256");
            assertThat(reason(dir, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.INCOMPLETE);
        }
        finally {
            Files.setPosixFilePermissions(data, all);
            Files.setPosixFilePermissions(list, all);
        }
    }

    @Test
    void Pack_폴더를_나열하지_못하면_서명이_없는_Pack으로_넘기지_않고_거부한다() throws IOException {
        Path dir = pack("sig-unlistable");
        org.junit.jupiter.api.Assumptions.assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"));
        try {
            // 들어갈 수는 있고 나열할 수는 없는 폴더. 서명 파일이 있는지 알 수 없다.
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("-wx------"));
            // 관리자 권한으로 도는 환경에서는 권한이 없어도 읽힌다: 건너뛴다.
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(dir));

            // 서명을 요구하지 않는 설치에서도 거부한다.
            assertThat(reason(dir, PackSignaturePolicy.none())).isEqualTo(PackSignatureRejectedException.Reason.INCOMPLETE);
            assertThat(PackSignature.check(dir, TRUSTING)).singleElement().satisfies(problem -> {
                assertThat(problem.file()).isEmpty();
                assertThat(problem.message()).contains("읽을 권한이 없습니다");
            });
        }
        finally {
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void 틀린_공개_열쇠의_오류는_까닭을_함께_담는다() {
        String notKey = Base64.getEncoder().encodeToString(new byte[] { 1, 2, 3 });

        assertThatThrownBy(() -> PackSignaturePolicy.of(notKey, false)).isInstanceOf(IllegalArgumentException.class)
            .hasCauseInstanceOf(java.security.GeneralSecurityException.class);
        assertThatThrownBy(() -> PackSignaturePolicy.of("base64 가 아닌 글!", false)).isInstanceOf(IllegalArgumentException.class)
            .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 너무_큰_서명_파일은_읽지_않고_거부한다() throws IOException {
        Path dir = pack("sig-huge");
        PackSigning.sign(dir, KEYS);
        Files.writeString(dir.resolve("MANIFEST.sig"), "A".repeat(4097));

        assertThat(reason(dir, TRUSTING)).isEqualTo(PackSignatureRejectedException.Reason.INCOMPLETE);
        assertThat(PackSignature.check(dir, TRUSTING)).singleElement()
            .satisfies(problem -> assertThat(problem.message()).contains("너무 큽니다"));
    }

    @Test
    void 글자를_담는_모양만_다른_같은_이름의_파일이_둘이면_그것_하나만_알린다() throws IOException {
        Path dir = pack("sig-same-name");
        PackSigning.sign(dir, KEYS);
        // 목록에 적힌 것과 풀어 적은 것. 내용이 다르다.
        Path decomposed = dir.resolve("data").resolve(java.text.Normalizer.normalize("행.csv", java.text.Normalizer.Form.NFD));
        try {
            Files.writeString(decomposed, "다른 내용", java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        catch (java.nio.file.FileAlreadyExistsException e) {
            // 두 모양을 같은 이름으로 보는 파일 시스템이다. 둘을 둘 수 없다: 건너뛴다.
            org.junit.jupiter.api.Assumptions.abort("이 파일 시스템은 두 모양의 이름을 같은 파일로 본다");
        }

        List<PackProblem> problems = PackSignature.check(dir, TRUSTING);

        assertThat(problems).singleElement().satisfies(problem -> {
            assertThat(problem.file()).isEqualTo("data/행.csv");
            assertThat(problem.message()).contains("같은 이름의 파일이 둘");
        });
    }

    @Test
    void 없는_폴더는_서명의_문제로_알리지_않는다() {
        Path missing = temp.resolve("no-such").resolve("sig-missing");

        assertThat(PackSignature.check(missing, PackSignaturePolicy.of(PackSigning.pem(KEYS), true))).isEmpty();
    }

    @Test
    void 쉼표로_끝난_공개_열쇠의_글은_읽지_못한_열쇠로_알린다() {
        String base64 = Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded());

        assertThatThrownBy(() -> PackSignaturePolicy.of(base64 + ",", false)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("2번째를 읽지 못했습니다");
    }

    // ── 설치 설정의 공개 열쇠 ────────────────────────────────────────────

    @Test
    void 공개_열쇠는_PEM과_쉼표로_나눈_base64를_받는다() {
        String base64 = Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded());
        String second = Base64.getEncoder().encodeToString(PackSigning.newKeyPair().getPublic().getEncoded());

        assertThat(PackSignaturePolicy.of(PackSigning.pem(KEYS), false).trustedKeys()).hasSize(1);
        assertThat(PackSignaturePolicy.of(base64 + " ,\n" + second, false).trustedKeys()).hasSize(2);
        assertThat(PackSignaturePolicy.of(null, false).trustedKeys()).isEmpty();
        assertThat(PackSignaturePolicy.of("  ", false).trustedKeys()).isEmpty();
    }

    @Test
    void 틀린_공개_열쇠와_열쇠_없이_서명을_요구하는_설정은_받지_않는다() {
        String p384 = PackSigning.pem(PackSigning.newKeyPair("secp384r1"));

        assertThatThrownBy(() -> PackSignaturePolicy.of("열쇠가 아닌 글", false)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("공개 열쇠");
        assertThatThrownBy(() -> PackSignaturePolicy.of("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----", false))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PackSignaturePolicy.of("-----BEGIN PUBLIC KEY-----\nAAAA", false))
            .isInstanceOf(IllegalArgumentException.class);
        // 몸통이 빈 PEM: 머리의 끝과 꼬리의 앞이 겹친다.
        assertThatThrownBy(() -> PackSignaturePolicy.of("-----BEGIN PUBLIC KEY-----END PUBLIC KEY-----", false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("읽지 못했습니다");
        assertThatThrownBy(() -> PackSignaturePolicy.of("-----BEGIN PUBLIC KEY-----\n-----END PUBLIC KEY-----", false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("읽지 못했습니다");
        assertThatThrownBy(() -> PackSignaturePolicy.of(p384, false)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("P-256");
        assertThatThrownBy(() -> PackSignaturePolicy.of("", true)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("공개 열쇠");
    }

    // ── 적재 ──────────────────────────────────────────────────────

    @Test
    void 서명이_훼손된_Pack은_적재하지_않고_적재된_Pack은_그대로다() throws IOException {
        PackLoader loader = new PackLoader(PackTestDatabase.dataSource(), TRUSTING);
        PackDefinitions definitions = new PackDefinitions(PackTestDatabase.dataSource());
        Path dir = pack("sig-load");
        PackSigning.sign(dir, KEYS);
        PackLoadResult first = loader.load(dir, LOADED_AT);
        assertThat(first.outcome()).isEqualTo(PackLoadResult.Outcome.LOADED);
        assertThat(first.signatureVerified()).isTrue();
        PackDefinition before = definitions.find("sig-load").orElseThrow();

        // 버전을 올린 Pack 이다. 서명은 고치기 전의 것이다.
        Path file = dir.resolve("pack.ttl");
        Files.writeString(file, Files.readString(file).replace("tabnit:packVersion \"1\"", "tabnit:packVersion \"2\""),
                StandardCharsets.UTF_8);
        PackSignatureRejectedException rejected = catchThrowableOfType(PackSignatureRejectedException.class,
                () -> loader.load(dir, LOADED_AT.plusSeconds(60)));

        assertThat(rejected).isNotNull();
        assertThat(rejected.reason()).isEqualTo(PackSignatureRejectedException.Reason.CONTENT_MISMATCH);
        assertThat(rejected.problems()).extracting(PackProblem::file).containsExactly("pack.ttl");
        assertThat(definitions.find("sig-load")).contains(before);

        // 다시 서명하면 받는다.
        PackSigning.sign(dir, KEYS);
        assertThat(loader.load(dir, LOADED_AT.plusSeconds(120)).outcome()).isEqualTo(PackLoadResult.Outcome.UPDATED);
        assertThat(definitions.find("sig-load").orElseThrow().packVersion()).isEqualTo("2");
    }

    @Test
    void 서명을_요구하는_적재는_서명이_없는_Pack을_적재하지_않는다() throws IOException {
        PackLoader loader = new PackLoader(PackTestDatabase.dataSource(), PackSignaturePolicy.of(PackSigning.pem(KEYS), true));
        Path dir = pack("sig-required");
        // 서명을 요구하지 않는 적재가 서명이 없는 Pack 을 받으면 서명을 검증했다고 하지 않는다.
        Path unsigned = pack("sig-not-required");
        assertThat(new PackLoader(PackTestDatabase.dataSource(), TRUSTING).load(unsigned, LOADED_AT).signatureVerified())
            .isFalse();

        PackSignatureRejectedException rejected = catchThrowableOfType(PackSignatureRejectedException.class,
                () -> loader.load(dir, LOADED_AT));

        assertThat(rejected.reason()).isEqualTo(PackSignatureRejectedException.Reason.UNSIGNED);
        assertThat(new PackDefinitions(PackTestDatabase.dataSource()).find("sig-required")).isEmpty();
    }

    // ── 도우미 ─────────────────────────────────────────────────────

    private static PackSignatureRejectedException.Reason reason(Path dir, PackSignaturePolicy policy) {
        PackSignatureRejectedException e = catchThrowableOfType(PackSignatureRejectedException.class,
                () -> PackSignature.require(dir, policy));
        assertThat(e).as("거부돼야 하는 Pack 을 받았다: " + dir).isNotNull();
        return e.reason();
    }

    private static String hash(Path dir, String file) throws IOException {
        return PackSigning.sha256(Files.readAllBytes(dir.resolve(file)));
    }

    private int made;

    private Path pack(String packId) throws IOException {
        Path dir = temp.resolve(packId + "-" + (made++)).resolve(packId);
        Files.createDirectories(dir.resolve("data"));
        Files.writeString(dir.resolve("pack.ttl"), PREFIXES + "<urn:tabnit:pack:" + packId + ":> a tabnit:Pack ; tabnit:packId \""
                + packId + "\" ; rdfs:label \"이름표 " + packId + "\" ; tabnit:packVersion \"1\" ; tabnit:formatVersion 1 ;"
                + " tabnit:defaultMaxDepth 2 .\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("ontology.ttl"), PREFIXES + "@prefix ex: <urn:tabnit:pack:" + packId + ":> .\n"
                + "ex:Thing a owl:Class ; rdfs:label \"것\" .\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("constraints.ttl"), "", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("data/행.csv"), "a,b\n1,2\n", StandardCharsets.UTF_8);
        return dir;
    }
}
