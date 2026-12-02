package com.altumlab.tabnit.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pack 폴더의 지문: 폴더 안의 모든 파일의 이름과 내용에서 만든 해시 하나 (D6 9절 "적재의 승인", D2 AD-498).
 *
 * <p>적재를 요청한 때의 폴더와 승인하는 때의 폴더가 같은지를 견주는 데 쓴다. 서명 파일을 포함해 모든 파일을 담는다.
 * 파일의 이름은 폴더 안에서의 길 (빗금으로 잇는다)이고, 이름의 글자 코드 순으로 늘어놓는다: 파일 시스템이 주는 차례에
 * 기대지 않는다. 바로가기는 따라가지 않는다: 바로가기와 그 밖의 파일이 아닌 것은 이름만 담는다.
 */
final class PackFingerprint {

    private PackFingerprint() {
    }

    /**
     * @return 소문자 16진 64자
     * @throws PackInvalidException 폴더나 그 안의 파일을 읽지 못했을 때
     */
    static String of(Path packDirectory) {
        Map<String, String> entries = new TreeMap<>(PackOrder.STRINGS);
        try {
            Files.walkFileTree(packDirectory, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    entries.put(nameOf(packDirectory, file), attributes.isRegularFile() ? "f " + sha256(file) : "x");
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException e) throws IOException {
                    if (e != null) {
                        throw e;
                    }
                    // 빈 폴더도 담는다: 폴더가 생기거나 없어진 것도 바뀐 것이다.
                    if (!directory.equals(packDirectory)) {
                        entries.put(nameOf(packDirectory, directory) + "/", "d");
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        catch (IOException e) {
            throw new PackInvalidException(packDirectory.toString(), List.of(new PackProblem("", "",
                    "Pack 폴더의 파일을 읽지 못해 폴더의 지문을 만들지 못했습니다 (" + e.getClass().getSimpleName()
                            + "). 서버가 폴더와 그 안의 파일을 읽을 수 있는지 확인한 뒤 다시 시도하세요.")));
        }
        MessageDigest digest = sha256();
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            // 이름의 길이를 앞에 적는다: 이름에 줄바꿈이 있어도 다른 폴더와 같은 글이 되지 않는다.
            byte[] name = entry.getKey().getBytes(StandardCharsets.UTF_8);
            digest.update((name.length + ":").getBytes(StandardCharsets.UTF_8));
            digest.update(name);
            digest.update((" " + entry.getValue() + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String nameOf(Path packDirectory, Path file) {
        StringBuilder name = new StringBuilder();
        for (Path part : packDirectory.relativize(file)) {
            if (name.length() > 0) {
                name.append('/');
            }
            name.append(part.toString());
        }
        return name.toString();
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            MessageDigest digest = sha256();
            byte[] buffer = new byte[65536];
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("이 자바에서 SHA-256 을 쓸 수 없습니다.", e);
        }
    }
}
