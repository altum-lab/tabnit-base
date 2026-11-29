package com.altumlab.tabnit.pack;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pack 의 서명을 검증한다 (D6 9절 "서명", D2 AD-472, AD-490). 만들지 않는다.
 *
 * <p>Pack 폴더의 맨 위에 파일 둘이 있다. {@code MANIFEST.sha256} 은 폴더의 모든 파일(이 둘은 빼고)의 SHA-256 과 이름을
 * 한 줄에 하나씩 적은 목록이고 (sha256sum 이 내는 모양), {@code MANIFEST.sig} 는 그 목록 파일의 바이트에 대한 ECDSA P-256
 * 서명(SHA-256, DER)을 base64 로 적은 것이다. 서명을 먼저 보고, 맞으면 목록과 폴더를 견준다.
 */
final class PackSignature {

    static final String MANIFEST = "MANIFEST.sha256";

    static final String SIGNATURE = "MANIFEST.sig";

    /** 서명 파일의 크기의 한도. P-256 의 서명은 base64 로 100바이트쯤이다. */
    private static final int MAX_SIGNATURE_BYTES = 4096;

    /** 목록 파일의 크기의 한도. 한 줄이 200바이트쯤이면 파일 8만 개다. */
    private static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;

    /** 목록의 한 줄: 해시(소문자 16진 64자), 빈칸, 빈칸이나 별표, 이름. */
    private static final Pattern LINE = Pattern.compile("([0-9a-f]{64}) [ *](.+)");

    private PackSignature() {
    }

    /**
     * 서명을 보고, 받을 수 없으면 까닭을 담아 던진다.
     *
     * @return 서명한 Pack 이고 서명이 맞았는가. 서명이 없는 Pack 을 받았으면 거짓이다
     * @throws PackSignatureRejectedException 서명이 맞지 않거나, 요구하는데 없을 때
     */
    static boolean require(Path packDirectory, PackSignaturePolicy policy) {
        Finding finding = find(packDirectory, policy);
        if (finding.reason() != null) {
            throw new PackSignatureRejectedException(packDirectory.toString(), finding.reason(), finding.problems());
        }
        return finding.signed();
    }

    /** 서명의 문제 전부. 받을 수 있으면 비어 있다. 파일 이름, 항목, 문구의 글자 코드 순이다. */
    static List<PackProblem> check(Path packDirectory, PackSignaturePolicy policy) {
        return find(packDirectory, policy).problems();
    }

    private record Finding(PackSignatureRejectedException.Reason reason, List<PackProblem> problems, boolean signed) {

        static Finding accepted(boolean signed) {
            return new Finding(null, List.of(), signed);
        }

        static Finding of(PackSignatureRejectedException.Reason reason, List<PackProblem> problems) {
            List<PackProblem> sorted = new ArrayList<>(problems);
            sorted.sort(PackOrder.PROBLEMS);
            return new Finding(reason, List.copyOf(sorted), false);
        }

        /** 목록의 줄의 문제는 줄의 차례 그대로 둔다 (글자로 견주면 10행이 2행보다 앞선다). */
        static Finding inLineOrder(PackSignatureRejectedException.Reason reason, List<PackProblem> problems) {
            return new Finding(reason, List.copyOf(problems), false);
        }

        static Finding of(PackSignatureRejectedException.Reason reason, String file, String message) {
            return of(reason, List.of(new PackProblem(file, "", message)));
        }
    }

    private static Finding find(Path packDirectory, PackSignaturePolicy policy) {
        Objects.requireNonNull(packDirectory, "Pack 폴더는 반드시 있어야 합니다");
        Objects.requireNonNull(policy, "서명을 어떻게 볼지는 반드시 있어야 합니다");
        if (!Files.isDirectory(packDirectory)) {
            // 폴더가 없다. 서명의 문제가 아니다: 읽는 쪽이 폴더가 없다고 알린다.
            return Finding.accepted(false);
        }
        Path manifestFile = packDirectory.resolve(MANIFEST);
        Path signatureFile = packDirectory.resolve(SIGNATURE);
        // 바로가기는 따라가지 않는다: 서명 파일이 폴더 밖의 것을 가리킬 수 없다.
        boolean hasManifest = Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS);
        boolean hasSignature = Files.isRegularFile(signatureFile, LinkOption.NOFOLLOW_LINKS);
        // 있는지는 폴더에 적힌 이름 그대로 본다: 대문자와 소문자를 가리지 않는 파일 시스템에서도 소문자로 적은
        // 파일을 서명 파일로 보지 않는다 (어느 파일 시스템에서나 같은 답이다).
        boolean manifestThere;
        boolean signatureThere;
        try (java.util.stream.Stream<Path> top = Files.list(packDirectory)) {
            List<String> names = top.map(path -> path.getFileName().toString()).toList();
            manifestThere = names.contains(MANIFEST);
            signatureThere = names.contains(SIGNATURE);
        }
        catch (IOException | UncheckedIOException e) {
            // 폴더를 열지 못했거나 훑다가 읽지 못했다. 서명 파일이 있는지 모른다: 서명이 없는 Pack 으로 넘기지 않고 거부한다.
            IOException cause = e instanceof UncheckedIOException unchecked ? unchecked.getCause() : (IOException) e;
            return Finding.of(PackSignatureRejectedException.Reason.INCOMPLETE, "", "Pack 폴더를 읽지 못해 서명 파일이 있는지 보지"
                    + " 못했습니다 (" + why(cause) + "). 서버가 이 폴더를 읽을 수 있는지 확인한 뒤 다시 적재하세요.");
        }
        hasManifest = hasManifest && manifestThere;
        hasSignature = hasSignature && signatureThere;
        if (!manifestThere && !signatureThere) {
            if (policy.required()) {
                return Finding.of(PackSignatureRejectedException.Reason.UNSIGNED, "", "이 설치는 서명한 Pack 만 받는데 이 Pack 에 서명이"
                        + " 없습니다. Pack 을 만든 곳에서 서명 파일 (" + MANIFEST + ", " + SIGNATURE + ")이 든 Pack 을 받아 다시 적재하세요.");
            }
            return Finding.accepted(false);
        }
        if (!hasManifest || !hasSignature) {
            return Finding.of(PackSignatureRejectedException.Reason.INCOMPLETE, hasManifest ? SIGNATURE : MANIFEST,
                    "서명 파일 둘 (" + MANIFEST + ", " + SIGNATURE + ") 가운데 이 파일이 없거나 파일이 아닙니다. 서명한 Pack 을 통째로"
                            + " 다시 받아 적재하세요.");
        }
        if (policy.trustedKeys().isEmpty()) {
            return Finding.of(PackSignatureRejectedException.Reason.NO_TRUSTED_KEY, SIGNATURE, "서명한 Pack 인데 이 설치에 서명을"
                    + " 검증할 공개 열쇠가 없습니다. 설치 설정에 Pack 을 만든 곳의 공개 열쇠를 적고 서버를 다시 띄운 뒤 적재하세요.");
        }
        byte[] manifest;
        byte[] signature;
        String reading = MANIFEST;
        try {
            manifest = readLimited(manifestFile, MAX_MANIFEST_BYTES);
            reading = SIGNATURE;
            signature = readLimited(signatureFile, MAX_SIGNATURE_BYTES);
        }
        catch (IOException e) {
            // 읽을 권한이 없거나 읽는 사이에 바뀌었다. 서버의 오류로 끝내지 않고 어느 파일인지 알린다.
            return Finding.of(PackSignatureRejectedException.Reason.INCOMPLETE, reading, "서명 파일을 읽지 못했습니다 (" + why(e)
                    + "). 서버가 이 파일을 읽을 수 있는지 확인한 뒤 다시 적재하세요.");
        }
        if (manifest == null || signature == null) {
            return Finding.of(PackSignatureRejectedException.Reason.INCOMPLETE, manifest == null ? MANIFEST : SIGNATURE,
                    "서명 파일이 너무 큽니다 (목록은 " + MAX_MANIFEST_BYTES + " 바이트, 서명은 " + MAX_SIGNATURE_BYTES
                            + " 바이트까지 받습니다). 서명한 Pack 을 통째로 다시 받아 적재하세요.");
        }
        if (!signedByAny(manifest, signature, policy.trustedKeys())) {
            return Finding.of(PackSignatureRejectedException.Reason.SIGNATURE_MISMATCH, SIGNATURE, "서명이 파일의 목록 (" + MANIFEST
                    + ")과 맞지 않습니다. 목록이나 서명이 고쳐졌거나, 이 설치가 믿는 열쇠로 한 서명이 아닙니다. Pack 을 만든 곳에서"
                    + " 다시 받아 적재하세요.");
        }
        List<PackProblem> problems = new ArrayList<>();
        Map<String, String> listed = readManifest(manifest, problems);
        if (!problems.isEmpty()) {
            return Finding.inLineOrder(PackSignatureRejectedException.Reason.MANIFEST_INVALID, problems);
        }
        Map<String, String> actual = hashFiles(packDirectory, problems);
        // 폴더를 훑으며 알린 문제 (파일이 아니다, 읽지 못했다, 이름이 겹친다). 이것만 그 이름과 그 아래의 파일을 덮는다:
        // 아래에서 더하는 문제 (없어졌다, 달라졌다, 더해졌다)는 다른 파일을 가리지 않는다.
        List<PackProblem> walked = List.copyOf(problems);
        for (Map.Entry<String, String> entry : listed.entrySet()) {
            String hash = actual.get(entry.getKey());
            if (hasProblem(walked, entry.getKey())) {
                // 이미 알린 파일이다 (파일이 아니다, 읽지 못했다, 이름이 겹친다). 내용은 견주지 않는다: 겹친 이름은
                // 어느 쪽을 먼저 읽었는지에 따라 해시가 달라진다.
                continue;
            }
            if (hash == null) {
                problems.add(new PackProblem(entry.getKey(), "", "서명한 목록에 있는 파일이 폴더에 없습니다. 서명한 뒤에 지워졌습니다."
                        + " 서명한 Pack 을 통째로 다시 받아 적재하세요."));
            }
            else if (!hash.equals(entry.getValue())) {
                problems.add(new PackProblem(entry.getKey(), "", "파일의 내용이 서명한 때와 다릅니다 (서명이 훼손됐습니다). 서명한 Pack 을"
                        + " 다시 받거나, 고친 것이 맞으면 Pack 을 만든 곳에서 다시 서명해 적재하세요."));
            }
        }
        for (String name : actual.keySet()) {
            if (!listed.containsKey(name) && !hasProblem(walked, name)) {
                problems.add(new PackProblem(name, "", "서명한 목록에 없는 파일입니다. 서명한 뒤에 더해졌습니다. 이 파일을 치우거나,"
                        + " Pack 을 만든 곳에서 다시 서명해 적재하세요."));
            }
        }
        return problems.isEmpty() ? Finding.accepted(true)
                : Finding.of(PackSignatureRejectedException.Reason.CONTENT_MISMATCH, problems);
    }

    /** 그 이름으로, 또는 그것이 든 폴더의 이름으로 이미 알린 문제가 있는가 (읽지 못한 폴더 아래의 파일은 따로 알리지 않는다). */
    private static boolean hasProblem(List<PackProblem> problems, String file) {
        return problems.stream()
            // 이름이 빈 문제는 Pack 폴더 자신의 것이다 (폴더를 훑지 못했다): 그 안의 모든 파일을 덮는다.
            .anyMatch(problem -> problem.file().equals(file) || problem.file().isEmpty()
                    || file.startsWith(problem.file() + "/"));
    }

    private static boolean signedByAny(byte[] manifest, byte[] signatureFile, List<PublicKey> keys) {
        byte[] der;
        try {
            // base64 는 줄을 나눠 적어도 된다. base64 가 아닌 글은 서명이 아니다.
            der = Base64.getMimeDecoder().decode(new String(signatureFile, StandardCharsets.ISO_8859_1).strip());
            if (der.length == 0 || !new String(signatureFile, StandardCharsets.ISO_8859_1).matches("[A-Za-z0-9+/=\\s]*")) {
                return false;
            }
        }
        catch (IllegalArgumentException e) {
            return false;
        }
        for (PublicKey key : keys) {
            try {
                Signature verifier = Signature.getInstance("SHA256withECDSA");
                verifier.initVerify(key);
                verifier.update(manifest);
                if (verifier.verify(der)) {
                    return true;
                }
            }
            catch (java.security.SignatureException e) {
                // 서명의 모양(DER)이 아니다. 맞지 않는 서명이다: 다음 열쇠로도 같으므로 여기서 끝낸다.
                return false;
            }
            catch (GeneralSecurityException e) {
                throw new IllegalStateException("이 자바에서 ECDSA P-256 의 서명을 검증할 수 없습니다.", e);
            }
        }
        return false;
    }

    /** 목록을 읽는다. 이름(폴더 안에서의 이름, 빗금으로 나눈다) → 해시. 틀린 줄은 문제로 더한다. */
    private static Map<String, String> readManifest(byte[] manifest, List<PackProblem> problems) {
        Map<String, String> listed = new TreeMap<>(PackOrder.STRINGS);
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(manifest))
                .toString();
        }
        catch (CharacterCodingException e) {
            problems.add(new PackProblem(MANIFEST, "", "파일의 목록이 UTF-8 이 아닙니다. Pack 을 만든 곳에서 목록을 UTF-8 로 다시 만들어"
                    + " 서명하세요."));
            return listed;
        }
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].endsWith("\r") ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            if (line.isEmpty()) {
                continue;
            }
            String item = (i + 1) + "행";
            Matcher matcher = LINE.matcher(line);
            String name = matcher.matches() ? normalized(matcher.group(2)) : null;
            if (name == null) {
                problems.add(new PackProblem(MANIFEST, item, "목록의 줄을 읽을 수 없습니다. 한 줄은 SHA-256 (소문자 16진 64자), 빈칸 둘,"
                        + " Pack 폴더 안에서의 파일 이름 (빗금으로 나눈다)입니다. 폴더 밖을 가리키는 이름과 서명 파일 자신은 적지 않습니다."
                        + " Pack 을 만든 곳에서 목록을 다시 만들어 서명하세요."));
            }
            else if (listed.putIfAbsent(name, matcher.group(1)) != null) {
                problems.add(new PackProblem(MANIFEST, item, "같은 파일을 두 번 적었습니다: " + name + ". Pack 을 만든 곳에서 목록을 다시"
                        + " 만들어 서명하세요."));
            }
        }
        return listed;
    }

    /** 목록에 적힌 이름을 견줄 모양으로 바꾼다. 받을 수 없는 이름이면 null. */
    private static String normalized(String written) {
        String name = written.startsWith("./") ? written.substring(2) : written;
        if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf('\u0000') >= 0) {
            return null;
        }
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                return null;
            }
        }
        // 같은 글자를 다르게 담는 파일 시스템이 있다 (한글의 자모를 풀어 담는다). 한 모양으로 맞춰 견준다.
        String composed = Normalizer.normalize(name, Normalizer.Form.NFC);
        return composed.equals(MANIFEST) || composed.equals(SIGNATURE) ? null : composed;
    }

    /** 폴더의 모든 파일의 해시. 서명 파일 둘은 뺀다. 파일이 아닌 것(바로가기 따위)은 문제로 더한다. */
    private static Map<String, String> hashFiles(Path packDirectory, List<PackProblem> problems) {
        Map<String, String> hashes = new TreeMap<>(PackOrder.STRINGS);
        try {
            // 바로가기는 따라가지 않는다: 따라간 곳이 Pack 폴더 밖일 수 있다.
            Files.walkFileTree(packDirectory, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    String name = nameOf(packDirectory, file);
                    if (name.equals(MANIFEST) || name.equals(SIGNATURE)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (name.equalsIgnoreCase(MANIFEST) || name.equalsIgnoreCase(SIGNATURE)) {
                        problems.add(new PackProblem(name, "", "서명 파일의 이름은 대문자와 소문자까지 " + MANIFEST + ", " + SIGNATURE
                                + " 여야 합니다. 이름을 고친 뒤 다시 적재하세요."));
                        return FileVisitResult.CONTINUE;
                    }
                    if (!attributes.isRegularFile()) {
                        problems.add(new PackProblem(name, "", "파일이 아닙니다 (바로가기나 그 밖의 것). 서명한 Pack 에는 파일과 폴더만 둘 수"
                                + " 있습니다. 이것을 치운 뒤 다시 적재하세요."));
                    }
                    else {
                        String hash;
                        try {
                            hash = sha256(file);
                        }
                        catch (IOException e) {
                            return visitFileFailed(file, e);
                        }
                        if (hashes.putIfAbsent(name, hash) != null && !hasProblem(problems, name)) {
                            problems.add(new PackProblem(name, "", "글자를 담는 모양만 다른 같은 이름의 파일이 둘 있습니다. 하나를 치운 뒤"
                                    + " 다시 서명해 적재하세요."));
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException e) {
                    // 폴더를 훑다가 읽지 못했다. 서버의 오류로 끝내지 않고 그 폴더를 알린다.
                    return e == null ? FileVisitResult.CONTINUE : visitFileFailed(directory, e);
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    // 읽을 권한이 없는 파일이나 폴더. 서버의 오류로 끝내지 않고 어느 것인지 알린다.
                    String name = nameOf(packDirectory, file);
                    if (!hasProblem(problems, name)) {
                        problems.add(new PackProblem(name, "", "파일이나 폴더를 읽지 못해 서명과 견주지 못했습니다 (" + why(e)
                                + "). 서버가 읽을 수 있는지 확인한 뒤 다시 적재하세요."));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        catch (IOException e) {
            throw new UncheckedIOException("Pack 폴더의 파일을 읽지 못했습니다: " + packDirectory, e);
        }
        return hashes;
    }

    /** 읽지 못한 까닭을 사용자에게 보일 글로. 서버의 경로는 담지 않는다. */
    private static String why(IOException e) {
        if (e instanceof java.nio.file.AccessDeniedException) {
            return "읽을 권한이 없습니다";
        }
        if (e instanceof java.nio.file.NoSuchFileException) {
            return "읽는 사이에 없어졌습니다";
        }
        return "읽는 중에 오류가 났습니다: " + e.getClass().getSimpleName();
    }

    /** 파일을 한도까지만 읽는다. 바로가기는 따라가지 않는다. 한도를 넘으면 null. */
    private static byte[] readLimited(Path file, int limit) throws IOException {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(limit + 1);
            return bytes.length > limit ? null : bytes;
        }
    }

    private static String nameOf(Path packDirectory, Path file) {
        StringBuilder name = new StringBuilder();
        for (Path part : packDirectory.relativize(file)) {
            if (name.length() > 0) {
                name.append('/');
            }
            name.append(part.toString());
        }
        return Normalizer.normalize(name.toString(), Normalizer.Form.NFC);
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("이 자바에서 SHA-256 을 쓸 수 없습니다.", e);
        }
    }
}
