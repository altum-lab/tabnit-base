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
 * 기대지 않는다.
 *
 * <p><b>바로가기와 그 밖의 파일이 아닌 것이 있는 폴더는 지문을 만들지 않고 거부한다.</b> 읽는 쪽은 바로가기를 따라가는데
 * 지문은 가리키는 곳의 내용을 담지 못한다: 받아 두면 요청한 뒤에 가리키는 곳을 바꿔, 승인한 것과 다른 내용을 적재할 수
 * 있다. 서명한 Pack 의 규칙 ({@link PackSignature})과 같다.
 */
final class PackFingerprint {

    private PackFingerprint() {
    }

    /**
     * @return 소문자 16진 64자
     * @throws PackInvalidException 폴더나 그 안의 파일을 읽지 못했을 때, 폴더 안에 바로가기나 그 밖의 파일이 아닌 것이 있을 때
     */
    static String of(Path packDirectory) {
        Map<String, String> entries = new TreeMap<>(PackOrder.STRINGS);
        // 파일이 아닌 것의 이름. 이름의 글자 코드 순으로 알린다.
        java.util.TreeSet<String> notFiles = new java.util.TreeSet<>(PackOrder.STRINGS);
        // 글자를 담는 모양만 다른 (또는 서버가 이름의 글자를 읽지 못해 같아진) 같은 이름의 파일.
        java.util.TreeSet<String> clashing = new java.util.TreeSet<>(PackOrder.STRINGS);
        // 읽지 못한 파일이나 폴더의 이름과 까닭.
        Map<String, String> unreadable = new TreeMap<>(PackOrder.STRINGS);
        try {
            Files.walkFileTree(packDirectory, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    // 바로가기는 따라가지 않으므로 바로가기인 폴더도 여기로 온다.
                    if (!attributes.isRegularFile()) {
                        notFiles.add(nameOf(packDirectory, file));
                        return FileVisitResult.CONTINUE;
                    }
                    try {
                        if (entries.put(nameOf(packDirectory, file), "f " + sha256(file)) != null) {
                            // 이름이 겹치면 한 파일이 지문에서 빠진다: 그 파일을 고쳐도 지문이 같다. 받지 않는다.
                            clashing.add(nameOf(packDirectory, file));
                        }
                    }
                    catch (IOException e) {
                        return visitFileFailed(file, e);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    // 서버의 오류로 끝내지 않고 어느 것을 읽지 못했는지 알린다. 서버의 경로는 담지 않는다.
                    unreadable.putIfAbsent(nameOf(packDirectory, file), e.getClass().getSimpleName());
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException e) {
                    if (e != null) {
                        return visitFileFailed(directory, e);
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
        if (!notFiles.isEmpty() || !unreadable.isEmpty() || !clashing.isEmpty()) {
            List<PackProblem> problems = new java.util.ArrayList<>();
            for (String name : clashing) {
                problems.add(new PackProblem(name, "", "같은 이름으로 읽히는 파일이 둘 있습니다 (글자를 담는 모양만 다르거나, 서버가"
                        + " 이름의 글자를 읽지 못합니다). 하나를 치우거나 이름을 바꾼 뒤 다시 시도하세요."));
            }
            for (Map.Entry<String, String> entry : unreadable.entrySet()) {
                problems.add(new PackProblem(entry.getKey(), "", "파일이나 폴더를 읽지 못해 폴더의 지문을 만들지 못했습니다 ("
                        + entry.getValue() + "). 서버가 읽을 수 있는지 확인한 뒤 다시 시도하세요."));
            }
            for (String name : notFiles) {
                problems.add(new PackProblem(name, "", "파일이 아닙니다 (바로가기나 그 밖의 것). 승인을 거쳐 적재하는 Pack 에는 파일과"
                        + " 폴더만 둘 수 있습니다: 바로가기가 가리키는 곳은 승인한 뒤에도 바뀔 수 있습니다. 이것을 치우거나 파일로 바꾼"
                        + " 뒤 다시 요청하세요."));
            }
            problems.sort(PackOrder.PROBLEMS);
            throw new PackInvalidException(packDirectory.toString(), problems);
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
        // 같은 글자를 다르게 담는 파일 시스템이 있다 (한글의 자모를 풀어 담는다). 한 모양으로 맞춘다: 같은 폴더를 다른
        // 파일 시스템으로 옮겨도 지문이 같다.
        return java.text.Normalizer.normalize(name.toString(), java.text.Normalizer.Form.NFC);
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
