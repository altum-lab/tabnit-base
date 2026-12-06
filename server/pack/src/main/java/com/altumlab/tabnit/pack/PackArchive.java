package com.altumlab.tabnit.pack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 적재한 Pack 의 정의 파일의 묶음 (D6 9절 "앞의 버전으로 되돌리기", D2 AD-540). 적재할 때마다 만들어 보관하고, 되돌릴 때
 * 풀어서 다시 읽는다.
 *
 * <p>담는 것은 적재가 읽는 정의 파일뿐이다: Pack 폴더 바로 아래의 정해진 넷 (Pack 자신, 온톨로지, 제약, 담당자 배정)과
 * 매핑·규칙의 폴더 바로 아래의, 이름이 .ttl 로 끝나는 파일이다. 입력 자료의 예시와 검증 질문은 담지 않는다. 같은 폴더는 같은 묶음이 된다: 이름의 글자 코드 순으로 담고 파일의 시각을 적지 않는다.
 */
final class PackArchive {

    /** 묶음에 담는 정의 파일의 크기의 한도. 넘으면 보관하지 않는다 (그 적재로는 되돌릴 수 없다). */
    static final long MAX_BYTES = 20L * 1024 * 1024;

    private PackArchive() {
    }

    /**
     * @param content 묶음 (zip)
     * @param hash 묶음의 SHA-256. 소문자 16진 64자
     */
    record Archived(byte[] content, String hash) {
    }

    /**
     * Pack 폴더의 정의 파일을 묶는다.
     *
     * @return 묶음. 정의 파일이 한도보다 크거나 읽지 못했으면 null (보관하지 않는다: 그 적재로는 되돌릴 수 없다)
     */
    static Archived of(Path directory) {
        TreeMap<String, Path> files = new TreeMap<>(PackOrder.STRINGS);
        try {
            // 적재가 읽는 파일만 담는다: 맨 위의 정의 파일과, 매핑과 규칙의 폴더 바로 아래의 정의 파일 (D6 9절). 그 밖의
            // 폴더 (입력 자료의 예시, 검증 질문)는 보지 않는다. 읽는 쪽이 바로가기를 따라가므로 여기서도 따라가 그 내용을
            // 담는다: 되돌린 정의가 적재한 정의와 같다.
            for (String name : TOP_FILES) {
                Path file = directory.resolve(name);
                if (Files.isRegularFile(file)) {
                    files.put(name, file);
                }
            }
            for (String folder : FOLDERS) {
                Path sub = directory.resolve(folder);
                if (Files.isDirectory(sub)) {
                    collect(files, sub, folder + "/");
                }
            }
            long total = 0;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                for (var entry : files.entrySet()) {
                    // 크기를 먼저 본다: 한도를 넘는 파일을 통째로 읽지 않는다.
                    total += Files.size(entry.getValue());
                    if (total > MAX_BYTES) {
                        return null;
                    }
                    byte[] content = Files.readAllBytes(entry.getValue());
                    ZipEntry item = new ZipEntry(entry.getKey());
                    // 시각을 고정한다: 같은 내용의 폴더는 같은 묶음이 된다.
                    item.setLastModifiedTime(FileTime.fromMillis(0));
                    zip.putNextEntry(item);
                    zip.write(content);
                    zip.closeEntry();
                }
            }
            byte[] content = bytes.toByteArray();
            return new Archived(content, hash(content));
        }
        catch (IOException | UncheckedIOException e) {
            // 보관하지 못해도 적재는 한다: 그 적재로는 되돌릴 수 없을 뿐이다 (적재 이력에 보관하지 않았다고 보인다).
            return null;
        }
    }

    /** 적재가 Pack 폴더 바로 아래에서 읽는 정의 파일 (D6 9절). 그 밖의 맨 위의 파일은 적재가 읽지 않는다: 담지 않는다. */
    private static final String[] TOP_FILES = { "pack.ttl", "ontology.ttl", "constraints.ttl", "assignments.ttl", "decision-tables.ttl" };

    /** 적재가 정의 파일을 읽는 하위 폴더 (D6 9절). */
    private static final String[] FOLDERS = { "mappings", "rules" };

    /** 그 폴더 바로 아래의 정의 파일을 담는다. 하위 폴더로 내려가지 않는다. */
    private static void collect(TreeMap<String, Path> files, Path folder, String prefix) throws IOException {
        try (Stream<Path> list = Files.list(folder)) {
            for (Path file : list.toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(".ttl") && Files.isRegularFile(file)) {
                    files.put(prefix + name, file);
                }
            }
        }
    }

    /**
     * 묶음을 임시 폴더에 푼다. 폴더의 이름이 Pack 의 식별자다. 다 쓰면 {@link #delete} 로 지운다.
     *
     * @return 푼 Pack 폴더
     */
    static Path extract(byte[] content, String packId) {
        Path directory = null;
        try {
            Path root = Files.createTempDirectory("tabnit-pack-archive");
            directory = root.resolve(packId);
            Files.createDirectories(directory);
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
                for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    Path into = directory;
                    Path target = into.resolve(entry.getName()).normalize();
                    // 묶음은 이 제품이 만든 것이지만, 폴더 밖으로 나가는 이름은 풀지 않는다.
                    if (!target.startsWith(into) || entry.isDirectory()) {
                        continue;
                    }
                    Files.createDirectories(target.getParent());
                    Files.write(target, zip.readAllBytes());
                }
            }
            return directory;
        }
        catch (IOException e) {
            if (directory != null) {
                delete(directory);
            }
            throw new UncheckedIOException("보관한 Pack 을 풀지 못했습니다. 서버의 임시 폴더에 쓸 수 있는지 확인하세요.", e);
        }
    }

    /** 푼 폴더를 그 위의 임시 폴더까지 지운다. 지우지 못해도 일은 끝난 것이다. */
    static void delete(Path directory) {
        Path root = directory.getParent();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        }
        catch (IOException e) {
            // 임시 폴더다. 남아도 저장된 것과 결과에는 닿지 않는다: 운영 체제가 치운다.
            root.toFile().deleteOnExit();
        }
    }

    private static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다", e);
        }
    }
}
